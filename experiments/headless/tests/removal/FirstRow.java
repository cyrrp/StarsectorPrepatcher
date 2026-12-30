import com.starsector.prepatcher.headless.core.IdentityRemoval;
import java.util.*;
import com.fs.starfarer.combat.entities.EmitterFactory;
import com.fs.starfarer.combat.entities.Poison;
public final class FirstRow {
  public static void main(String[] args) {
    Object match = new EmitterFactory();
    int n = 0;
    for (int size = 0; size < 550; size++) for (int hit = -1; hit < size; hit++) {
      var a = new ArrayList<>(Collections.nCopies(size, (Object) null));
      if (hit >= 0) {
        a.set(hit, match);
        for (int dup = hit + 1; dup < size; dup += 23) a.set(dup, match);
      }
      var b = new ArrayList<>(a);
      if (a.remove(match) != IdentityRemoval.remove(b, match) || !a.equals(b))
        throw new AssertionError(size + " " + hit);
      if (hit >= 0) {
        a.add(hit, match);
        var poison = new Poison(match);
        if (!IdentityRemoval.remove(a, poison) || poison.seen != hit + 1 || !a.equals(b))
          throw new AssertionError(size + " " + hit);
      }
      n++;
    }
    System.out.println("PASS first-index positions, duplicates, custom equality, absent keys and null entries: " + n);
  }
}
