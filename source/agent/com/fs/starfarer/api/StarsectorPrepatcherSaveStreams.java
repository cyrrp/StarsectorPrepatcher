package com.fs.starfarer.api;

import com.github.luben.zstd.ZstdInputStreamNoFinalizer;
import com.github.luben.zstd.ZstdOutputStreamNoFinalizer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.util.Arrays;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class StarsectorPrepatcherSaveStreams {
  private static final byte[] FRAME = {0x28, (byte) 0xb5, 0x2f, (byte) 0xfd};

  private StarsectorPrepatcherSaveStreams() {}

  public static InputStream read(InputStream raw) throws IOException {
    if (raw instanceof ZipInputStream) return raw;
    PushbackInputStream in = new PushbackInputStream(raw, FRAME.length);
    byte[] header = in.readNBytes(FRAME.length);
    in.unread(header);
    if (!Arrays.equals(header, FRAME)) return in;
    try {
      return new ZstdInputStreamNoFinalizer(in);
    } catch (LinkageError failure) {
      throw new IOException("Cannot load Zstandard to read campaign.xml", failure);
    }
  }

  public static void verify(InputStream in) throws IOException {
    // XStream can return at the root end tag before the frame checksum.
    if (in instanceof ZstdInputStreamNoFinalizer) in.transferTo(OutputStream.nullOutputStream());
  }

  public static OutputStream write(OutputStream raw) throws IOException {
    if (raw instanceof ZipOutputStream) return raw;
    OutputStream stream = raw;
    try {
      ZstdOutputStreamNoFinalizer out = new ZstdOutputStreamNoFinalizer(raw, 1);
      stream = out;
      return out.setChecksum(true);
    } catch (IOException | RuntimeException | LinkageError failure) {
      // The game registers the returned stream for cleanup only after this call.
      try {
        stream.close();
      } catch (IOException | RuntimeException | LinkageError close) {
        failure.addSuppressed(close);
      }
      throw new IOException("Cannot start Zstandard compression for campaign.xml", failure);
    }
  }
}
