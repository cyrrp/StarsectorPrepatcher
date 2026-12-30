package com.fs.starfarer.renderers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Verify that changing the number of renderer-side seeds and shuffles leaves combat draws intact. */
public final class VisualConsumer {
  public static void consume() {
    new Random().nextLong();
    Collections.shuffle(new ArrayList<>(List.of(1, 2, 3)));
    Math.random();
  }
}
