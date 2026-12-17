package com.starsector.prepatcher.runtime;

import com.fs.starfarer.api.StarsectorPrepatcherSaveStreams;
import java.io.*;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class SaveStreamsTest {
  public static void main(String[] args) throws IOException {
    byte[] data = new byte[512 * 1024];
    new Random(42).nextBytes(data);
    for (int length : new int[]{0, 1, 3, 4, data.length}) {
      byte[] plain = Arrays.copyOf(data, length);
      try (var in = StarsectorPrepatcherSaveStreams.read(new ByteArrayInputStream(plain))) {
        if (!Arrays.equals(in.readAllBytes(), plain)) throw new AssertionError("plain XML prefix changed");
        StarsectorPrepatcherSaveStreams.verify(in);
      }
    }
    try (var in = new ZipInputStream(InputStream.nullInputStream());
         var out = new ZipOutputStream(OutputStream.nullOutputStream())) {
      if (StarsectorPrepatcherSaveStreams.read(in) != in || StarsectorPrepatcherSaveStreams.write(out) != out)
        throw new AssertionError("game ZIP streams wrapped");
    }
    var bytes = new ByteArrayOutputStream();
    try (var out = StarsectorPrepatcherSaveStreams.write(bytes)) {
      out.write(data);
      out.flush();
    }
    byte[] frame = bytes.toByteArray();
    if ((frame[4] & 4) == 0) throw new AssertionError("missing Zstandard checksum flag");
    try (var in = StarsectorPrepatcherSaveStreams.read(new ByteArrayInputStream(frame))) {
      if (!Arrays.equals(data, in.readAllBytes())) throw new AssertionError("round trip");
      StarsectorPrepatcherSaveStreams.verify(in);
    }
    reject(Arrays.copyOf(frame, frame.length - 1));
    frame[frame.length - 1] ^= 1;
    reject(frame);
    System.out.println("OK plain, ZIP identity, Zstandard round trip, truncation and checksum");
  }

  private static void reject(byte[] frame) throws IOException {
    try (var in = StarsectorPrepatcherSaveStreams.read(new ByteArrayInputStream(frame))) {
      in.read();
      try {
        StarsectorPrepatcherSaveStreams.verify(in);
        throw new AssertionError("accepted damaged frame");
      } catch (IOException expected) {
        // Simulate XStream returning before the checksum.
      }
    }
  }
}
