package cc.sirrus.ysmlib.scene.fbx;

import cc.sirrus.ysmlib.scene.*;
import cc.sirrus.ysmlib.scene.io.*;
import com.google.gson.stream.JsonReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Bounded, memory-only document reader. External dependency access is never inferred from stored file paths. */
public final class FbxReader {
  public FbxDocument read(ByteData source,ReadLimits limits) throws AssetFormatException {
    try {
      var nativeSnapshot = FbxNativeReactor.source(source, limits);
      try (var input = nativeSnapshot.input();
           var reader = new JsonReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
        return FbxSnapshots.document(source, reader, true);
      }
    } catch (UnsatisfiedLinkError | SecurityException | IllegalStateException unavailable) {
      throw new AssetFormatException("OhMyYSMLib native FBX unavailable", unavailable);
    } catch (AssetFormatException malformed) {
      throw malformed;
    } catch (java.io.IOException | RuntimeException malformed) {
      throw new AssetFormatException("Invalid FBX snapshot", malformed);
    }
  }
}
