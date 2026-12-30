package com.fs.starfarer.combat.entities;
public final class Poison {
  public int seen;
  public final Object value;
  public Poison(Object value) {
    this.value = value;
  }
  @Override
  public int hashCode() {
    throw new AssertionError();
  }
  @Override
  public boolean equals(Object other) {
    seen++;
    return other == value;
  }
}
