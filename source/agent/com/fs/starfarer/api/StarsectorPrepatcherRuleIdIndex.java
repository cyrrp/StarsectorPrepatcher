package com.fs.starfarer.api;

import com.fs.starfarer.api.campaign.rules.RuleAPI;
import java.util.*;

public final class StarsectorPrepatcherRuleIdIndex {
  private static final class Seen {
    final LinkedHashSet<?> bucket;
    final Set<String> ids = new HashSet<>();
    Iterator<?> witness;
    Seen(LinkedHashSet<?> bucket) {
      this.bucket = bucket;
    }
    boolean valid() {
      if (witness == null || ids.size() != bucket.size()) return false;
      try {
        witness.next();
        return true;
      } catch (ConcurrentModificationException | NoSuchElementException changed) {
        return false;
      }
    }
  }

  private final IdentityHashMap<LinkedHashSet<?>, Seen> ids = new IdentityHashMap<>();
  private Seen pending;

  public static Iterator<?> previous(LinkedHashSet<?> bucket, RuleAPI candidate, StarsectorPrepatcherRuleIdIndex file) {
    file.pending = null;
    if (bucket.getClass() != LinkedHashSet.class) return bucket.iterator();
    var seen = file.ids.get(bucket);
    if (seen == null || !seen.valid()) {
      seen = new Seen(bucket);
      for (Object prior : bucket) {
        if (prior == null || prior.getClass() != candidate.getClass()) return bucket.iterator();
        String id = ((RuleAPI) prior).getId();
        if (id == null || !seen.ids.add(id)) return bucket.iterator();
      }
      file.ids.put(bucket, seen);
    }
    String id = candidate.getId();
    if (id == null || !seen.ids.add(id)) return bucket.iterator();
    file.pending = seen;
    return Collections.emptyIterator();
  }

  public void published() {
    if (pending != null) pending.witness = pending.bucket.iterator();
  }
}
