# StarsectorPrepatcher

[English](README.md) | [Русский](README_RU.md)

Current version: **0.25.0** for **Starsector 0.98.5a-RC10** (Windows/Linux).

The faster production lookup works with standard **AoTD — Theory of Toolbox 2.0.2**. For the additional market optimizations, install and enable [Scheduler Fork `2.0.2-spp3`](https://github.com/cyrrp/AoTD-ToolboxTheory-Scheduler-Fork) in place of standard AoTD.

If you use Fast Rendering, keep its merged agent before Prepatcher. Use [**Fast Rendering v1.0.10-cyrrp**](https://github.com/cyrrp/starsector-render/releases/tag/v1.0.10-cyrrp) for compressed GraphicsLib normal maps and deferred loading of DDS sprites. Replace the FR JAR your launcher uses, keeping the existing filename. If you regenerate your Mikohime configuration, check the FR version in the game log afterwards.

Keep your GraphicsLib cache when updating. With this pair, the first launch on compatible hardware takes longer to prepare BC7 copies of generated normal maps in GraphicsLib's `cache/bc7`. They save video memory and can slightly change lighting. PNGs remain available if BC7 fails or a new map appears during play. To use PNGs only, set `graphicsLib.normalMapBC7=false` in `prepatcher.properties` and restart. This keeps the cached files. With AFAP and full map preloading, rebuild the snapshot to apply the change to textures already in it.

## Saves and removal

By default, the agent writes `campaign.xml` with Zstandard compression on Windows and Linux x64. Existing XML and game ZIP saves still load. The game's `compressSaveGameData=true` setting keeps its own ZIP format.

**Before removing or downgrading the agent**, set `patch.zstdSaveCompression=false` in `prepatcher.properties`. For plain XML, also leave `compressSaveGameData=false` in the game settings. Restart with the agent and resave each campaign you want to keep. The AoTD Scheduler Fork also requires an active Prepatcher at startup, even for XML. Older slots and backups stay in their original format. Zstandard saves require the agent, including when you share them.

## Windows installation

1. Close Starsector.
2. Extract the mod as `<Starsector>\mods\StarsectorPrepatcher`.
3. Install the javaagent. For vanilla, add the following to `<Starsector>\vmparams` on its existing argument line, after any other `-javaagent` entries and before `-classpath`:

   ```text
   -javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar
   ```

   **OR**

   Run the included `StarsectorPrepatcher.bat`, choose **Install javaagent**, and select the launch paths you use. It edits vanilla, the separate [Faster Rendering](https://github.com/Halke1986/starsector-render) launcher (`fr.vmparams`), and original Mikohime automatically with timestamped backups. Configure original Mikohime once before installing the agent.

   [Gaius's modular Mikohime v0.8.3 configurator](https://github.com/GaiusCassiusL/Starsector_Mikohime-Unofficial-Java28-Configurator) has built-in Prepatcher support: enable **StarsectorPrepatcher** there, generate the configuration, and launch with `Miko_Rouge.bat` for live console output. `Miko_Silent.bat`, if available, starts the game without a console. Our installer detects this integration and displays instructions without editing its files. Selecting **Mikohime** is sufficient when Faster Rendering runs through Mikohime; the separate **FasterRendering** target is not needed for that launch path.
4. Enable **StarsectorPrepatcher** in the launcher (recommended for patch status in the game log) and start the game.

To remove: for Gaius's Mikohime with built-in integration, disable **StarsectorPrepatcher** in `Configure_Me.cmd` and regenerate the configuration before deleting the mod folder. For other launch paths, run `StarsectorPrepatcher.bat` and choose **Remove javaagent** (it backs up each changed file with a timestamp), or delete the `-javaagent` entry manually.

On Windows x64 the game follows the default audio output and uses standard stereo for
headphones by default. Keep the entire `lib/windows` folder when updating. Leave the game
and Mikohime audio libraries in place. The modified OpenAL Soft library, its license and
its source archive are in `lib/windows`.

If you disabled audio switching because the sound changed, set `patch.followDefaultAudioDevice=true`
in `prepatcher.properties` and restart the game. To use another audio patch or let the launcher
choose the library, set it to `false` and restart.

## Linux installation

1. Close Starsector.
2. Extract the release ZIP as `<Starsector>/mods/StarsectorPrepatcher`.
3. Choose the launch method matching the script you run:

   - **Vanilla (`starsector.sh`) or standalone Faster Rendering shell launcher:** back up that launch script, open it in a text editor, and add this line inside its existing `java` command, after any other `-javaagent` lines and before `-classpath` (keep the trailing `\`):

     ```sh
     -javaagent:./mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar \
     ```

     Then start Starsector by running that script in a terminal from `<Starsector>` (for vanilla, `./starsector.sh`).

   - **Mikohime (`Miko_Simple.txt`, with or without Faster Rendering):** do **not** edit `Miko_Simple.txt`, `starsector.sh`, or `StarsectorPrepatcher.sh`. Instead, open a terminal in `<Starsector>` and start Starsector with my mod's launch script (`mods/StarsectorPrepatcher/StarsectorPrepatcher.sh`) — it reads `Miko_Simple.txt` and loads Prepatcher automatically. (If Mikohime uses a different file instead of `Miko_Simple.txt`, pass `PREPATCHER_ARGS="/path/to/file"` before `bash`.)

     Set `JAVA_HOME` to the Java folder your Mikohime launcher uses — the directory containing `bin/java`, not the `java` file itself (for example, check your Mikohime launch script such as `Miko_Rouge.sh`):

     ```sh
     JAVA_HOME="/path/to/java-folder" bash ./mods/StarsectorPrepatcher/StarsectorPrepatcher.sh
     ```

     If running `java -version` in your terminal already shows that same Java version, you can run without specifying a folder:

     ```sh
     env -u JAVA_HOME bash ./mods/StarsectorPrepatcher/StarsectorPrepatcher.sh
     ```

4. In Starsector's launcher window, enable **StarsectorPrepatcher** in the Mods list (recommended — shows patch status in the game log), plus **Scheduler Fork** if you use AoTD, and start the game.

To remove: delete the added `-javaagent` line from `starsector.sh` (or your Faster Rendering launch script), or go back to starting the game with your normal Mikohime launch script.

StarsectorPrepatcher is distributed under the terms in [`LICENSE`](LICENSE).
