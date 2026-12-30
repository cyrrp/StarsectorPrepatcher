package com.starsector.prepatcher.agent;

import java.lang.classfile.ClassFile;
import java.nio.file.Path;

/** Run the installed RC10 namespace and the full ordered agent pipeline without starting the game. */
public final class CampaignPipelineCheck {
  public static byte[] verify(String name, byte[] input, Path properties) throws Exception {
    var loader = CampaignPipelineCheck.class.getClassLoader();
    var config = PrepatcherConfig.load(properties);
    var plan = new PrepatcherTransformer(config, loader);
    var pipeline = PrepatcherAgent.createOrderedPipeline(config, plan, loader, Path.of("mods/StarsectorPrepatcher"),
        false, true, true, true, true, true);
    var output = pipeline.transform(loader, name, null, null, input);
    if (output == null) throw new AssertionError("Prepatcher did not transform the campaign manager");
    var errors = ClassFile.of().verify(output);
    if (!errors.isEmpty()) throw errors.getFirst();
    return output;
  }
}
