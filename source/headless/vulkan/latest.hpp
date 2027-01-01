#pragma once

#include "views.hpp"
#include <chrono>
#include <charconv>
#include <set>
#include <utility>
#include <filesystem>
#include <fcntl.h>
#include <poll.h>
#include <sys/inotify.h>
#include <sys/stat.h>
#include <unistd.h>

// Linux. The sampler renames view.hlv.part and only then commits frames.tsv.
// Observe directories, since a watch on one snapshot would follow the old inode.
class Latest {
    using Path = std::filesystem::path;
    using Clock = std::chrono::steady_clock;
    struct File {
        int fd;
        explicit File(int fd) : fd(fd) {}
        File(const File&) = delete;
        File& operator=(const File&) = delete;
        ~File() { if (fd >= 0) ::close(fd); }
        bool read(char* target, size_t remaining) {
            while (remaining) {
                auto n = ::read(fd, target, remaining);
                if (n < 0 && errno == EINTR) continue;
                if (n <= 0) return false;
                remaining -= n;
                target += n;
            }
            return true;
        }
    };
    File events{inotify_init1(IN_CLOEXEC | IN_NONBLOCK)}, previous{-1};
    Path root, stage, relative, active;
    int waitMs;
    struct stat seen{};
    bool done = false;
    File assets{-1};
    off_t indexBytes = -1;
    uint64_t imageBytes{};
    static constexpr int flags = O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK;

    bool watch(const Path& dir, bool children) {
        if (inotify_add_watch(events.fd, dir.c_str(), IN_ONLYDIR | IN_MOVED_TO | IN_MOVED_FROM | IN_DELETE_SELF |
                (children ? IN_CREATE | IN_DELETE : 0)) >= 0) return true;
        if (errno == ENOENT) return false;
        throw std::system_error(errno, std::generic_category(), dir.string());
    }

    bool snapshot(const Path& dir, Views& views) {
        // Check before opening the view. A concurrent commit must cause another pass.
        bool closed = std::filesystem::is_regular_file(dir / "frames.tsv");
        auto path = dir / "view.hlv";
        File file{::open(path.c_str(), O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC)};
        if (file.fd < 0) {
            if (errno == ENOENT) { active.clear(); return false; }
            throw std::system_error(errno, std::generic_category(), path.string());
        }
        struct stat st{};
        if (::fstat(file.fd, &st) || !S_ISREG(st.st_mode))
            throw std::runtime_error("Expected regular view.hlv");
        done = closed;
        if (active.empty()) active = dir;
        // Keeping the last descriptor open excludes inode reuse, including during
        // a burst of skipped ticks or a rename from stage/set into the run directory.
        if (previous.fd >= 0 && st.st_dev == seen.st_dev && st.st_ino == seen.st_ino) return false;
        views.read(file);
        if (st.st_size != views.size()) throw std::runtime_error("Trailing snapshot data");
        seen = st;
        std::swap(previous.fd, file.fd);
        return true;
    }

    Path findStage() const {
        for (const auto& entry : std::filesystem::directory_iterator(root)) {
            if (!entry.path().filename().string().starts_with("stage-")) continue;
            // A directory entry may already be gone by the time we inspect it.
            std::error_code ec;
            if (std::filesystem::is_directory(entry.path(), ec)) return entry.path();
            if (ec && ec != std::errc::no_such_file_or_directory)
                throw std::system_error(ec, entry.path().string());
        }
        return {};
    }

    bool locate(Views& views) {
        // run.py moves the log first. Only the disappearance of the stage after
        // that move makes a missing artifact terminal. Reopen the final path
        // even if the last directory scan or opened snapshot predated the move.
        if (std::filesystem::is_regular_file(root / "simulation.log") && findStage().empty()) {
            auto final = root / relative;
            for (auto file : {"frames.tsv", "view.hlv"})
                if (!std::filesystem::is_regular_file(final / file))
                    throw std::runtime_error("Run ended without " + (final / file).string());
            return snapshot(final, views);
        }
        if (!active.empty()) {
            if (snapshot(active, views)) return true;
            if (!active.empty()) return false;
        }
        if (stage.empty()) stage = findStage();
        if (!stage.empty() && watch(stage, true) && watch(stage / "set", !relative.empty())) {
            auto dir = stage / "set" / relative;
            if ((relative.empty() || watch(dir, false)) && snapshot(dir, views)) return true;
            if (done) return false;
        }
        auto dir = root / relative;
        return (relative.empty() || watch(dir, false)) && snapshot(dir, views);
    }

public:
    Latest(Path run, int battle, int timeout) : root(run), waitMs(timeout) {
        if (battle > 1) relative = "battle-" + std::to_string(battle);
        if (events.fd < 0) throw std::system_error(errno, std::generic_category(), "inotify");
        if (!watch(root, true)) throw std::runtime_error("Cannot watch run directory");
    }

    // The producer only adds IDs and commits their index before publishing a view.
    // Keep the directory open across the stage handover. Never use a resource name as a path.
    std::vector<Views::Rect> index(bool startup) {
        if (assets.fd < 0) {
            if (stage.empty()) stage = findStage();
            if (!stage.empty()) assets.fd = ::open((stage / "set/textures").c_str(), flags | O_DIRECTORY);
            if (assets.fd < 0) assets.fd = ::open((root / "textures").c_str(), flags | O_DIRECTORY);
            if (assets.fd < 0 && errno == ENOENT) return {}; // No capture directory.
            if (assets.fd < 0) throw std::runtime_error("Cannot open live textures");
        }
        struct stat st{};
        auto file = startup ? "live-index.tsv" : "late-index.tsv";
        if (!startup) {
            if (::fstatat(assets.fd, file, &st, AT_SYMLINK_NOFOLLOW)) {
                if (errno == ENOENT && indexBytes < 0) return {};
                throw std::runtime_error("Missing live material index");
            }
            if (indexBytes == st.st_size && S_ISREG(st.st_mode)) return {};
        }
        File index{::openat(assets.fd, file, flags)};
        // Older complete recordings only have index.tsv. An empty startup index is authoritative.
        if (startup && index.fd < 0 && errno == ENOENT) {
            index.fd = ::openat(assets.fd, "index.tsv", flags);
            if (index.fd < 0 && errno == ENOENT) return {};
        }
        if (index.fd < 0 || ::fstat(index.fd, &st) || !S_ISREG(st.st_mode) ||
            st.st_size < indexBytes || st.st_size > (65 << 20))
            throw std::runtime_error("Invalid live material index");
        if (!startup) indexBytes = st.st_size;
        std::string contents(st.st_size, 0);
        if (!index.read(contents.data(), contents.size())) throw std::runtime_error("Incomplete live material index");
        std::string_view rest(contents);
        std::vector<Views::Rect> rows;
        std::set<uint32_t> seen;
        while (!rest.empty()) {
            auto field = [&] {
                uint32_t value{};
                auto [p, ec] = std::from_chars(rest.begin(), rest.end(), value);
                if (ec != std::errc{} || p == rest.end() || *p != '\t' || !value)
                    throw std::runtime_error("Invalid live material field");
                rest.remove_prefix(p + 1 - rest.begin());
                return value;
            };
            auto id = field(), w = field(), h = field();
            auto end = rest.find('\n');
            if (id > INT32_MAX || w > 16384 || h > 16384 || !seen.insert(id).second ||
                seen.size() > 256 || end == rest.npos || rest.find('\t') < end)
                throw std::runtime_error("Invalid live material row");
            rest.remove_prefix(end+1);
            rows.push_back({id,0,0,w,h});
        }
        return rows;
    }

    struct Image { uint32_t pitch; std::vector<uint32_t> pixels; };
    Image load(Views::Rect rect) {
        auto id=rect.id, w=rect.w, h=rect.h;
        struct stat st{};
        File image{::openat(assets.fd, (std::to_string(id) + ".txr").c_str(), flags)};
        uint32_t header[4];
        if (image.fd < 0 || ::fstat(image.fd, &st) || !S_ISREG(st.st_mode) || st.st_size < 16 ||
            (imageBytes += st.st_size) > (64u << 20) || !image.read(reinterpret_cast<char*>(header), 16) ||
            std::memcmp(header,"TXR1",4) || header[1] != id || header[2] < w || header[3] < h ||
            uint64_t(header[2]) * header[3] != uint64_t(st.st_size - 16) / 4 || st.st_size % 4)
            throw std::runtime_error("Invalid live TXR1");
        std::vector<uint32_t> pixels((st.st_size-16)/4);
        if (!image.read(reinterpret_cast<char*>(pixels.data()), st.st_size-16))
            throw std::runtime_error("Incomplete live TXR1");
        return {header[2],std::move(pixels)};
    }

    template<class Wait> bool next(Views& views, Wait wait) {
        auto deadline = Clock::now() + std::chrono::milliseconds(waitMs);
        bool initial = previous.fd < 0;
        while (!done) {
            if (!initial) {
                auto left = std::chrono::ceil<std::chrono::milliseconds>(deadline - Clock::now()).count();
                pollfd p{events.fd, POLLIN, 0};
                if (left <= 0) throw std::runtime_error("No new view after tick " + std::to_string(views.tick()));
                int rc = wait(p, left);
                if (rc < 0 && errno == EINTR) continue;
                if (rc < 0 || p.revents & (POLLERR | POLLHUP | POLLNVAL))
                    throw std::runtime_error("View watch failed");
                if (!rc) continue;
            }
            initial = false;
            // Coalesce all outstanding publications before opening the latest snapshot.
            char data[16384];
            if (::read(events.fd, data, sizeof(data)) < 0 && errno != EAGAIN && errno != EINTR)
                throw std::runtime_error("Cannot read directory notifications");
            if (locate(views)) return true;
        }
        return false;
    }
};
