import com.starsector.prepatcher.headless.core.IdentityRemoval;
import com.fs.starfarer.api.combat.CollisionGridAPI;
import com.fs.starfarer.combat.entities.CustomCombatEntity;
import com.fs.starfarer.combat.entities.EmitterFactory;
import com.fs.util.container.repo.ObjectRepository;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

public final class RemovalCheck {
  static final boolean apply = RemovalAgent.apply;
  static void require(boolean valid) {
    if (!valid) throw new AssertionError();
  }
  static final List<String> operations = new ArrayList<>();
  record Key(int value) {
    @Override
    public int hashCode() {
      operations.add("hash" + value);
      return value % 3;
    }
    @Override
    public boolean equals(Object other) {
      operations.add("eq" + value);
      return other instanceof Key(int n) && n == value;
    }
  }
  @SuppressWarnings("serial")
  static final class Custom extends ArrayList<Object> {
    @Override
    public boolean remove(Object value) {
      operations.add("remove");
      return super.remove(value);
    }
    @Override
    public Object remove(int index) {
      throw new AssertionError();
    }
    @Override
    public int size() {
      throw new AssertionError();
    }
  }
  static final ArrayList<Object> items = new ArrayList<>();
  static List<String> semantics() throws Exception {
    operations.clear();
    var repo = new ObjectRepository();
    Class<?> listener = Class.forName("com.fs.util.container.repo.ObjectRepository$o");
    var hook = Proxy.newProxyInstance(RemovalCheck.class.getClassLoader(), new Class<?>[]{listener}, (p, m, a) -> {
      operations.add(m.getName() + repo.size());
      return null;
    });
    repo.getClass().getMethod("setListener", listener).invoke(repo, hook);
    var center = new Vector2f();
    var type = Class.forName("com.fs.starfarer.combat.E.G");
    var c = type.getConstructor(float.class, float.class, float.class, float.class, float.class);
    var grid = (CollisionGridAPI) c.newInstance(-3000f, 3000f, -3000f, 3000f, 300f);
    var values = new ArrayList<>();
    for (int i = 0; i < 80; i++) {
      var value = items.get(i);
      require(repo.add(value));
      grid.addObject(value, center, 60, 60);
      values.add(value);
    }
    var original = grid.getCheckIterator(center, 120, 120);
    var initial = new ArrayList<>(values);
    var live = repo.getList(Object.class);
    for (int i = 0; i < 30; i++) {
      var v = values.remove(4 + i);
      Object probe = v instanceof Key k ? new Key(k.value()) : v;
      require(repo.remove(probe) && !repo.remove(probe));
      grid.removeObject(probe, center, 60, 60);
      require(live == repo.getList(Object.class) && values.equals(live));
    }
    original.forEachRemaining(v -> require(initial.removeFirst() == v));
    require(initial.isEmpty());
    grid.getCheckIterator(center, 120, 120).forEachRemaining(v -> require(values.removeFirst() == v));
    require(values.isEmpty());
    var item = new EmitterFactory();
    var duplicates = new ArrayList<Object>(Collections.nCopies(64, null));
    duplicates.set(11, item);
    duplicates.set(14, item);
    var iter = duplicates.iterator();
    require(IdentityRemoval.remove(duplicates, item) && duplicates.get(13) == item && duplicates.get(11) == null);
    try {
      iter.next();
      throw new AssertionError();
    } catch (ConcurrentModificationException expected) {}
    require(IdentityRemoval.remove(duplicates, null) && duplicates.size() == 62);
    require(!IdentityRemoval.remove(duplicates, new EmitterFactory()));
    var custom = new Custom();
    custom.add(item);
    require(IdentityRemoval.remove(custom, item));
    require(operations.getLast().equals("remove") && GridSnapshot.installed);
    require(RemovalAgent.transformed == (RemovalAgent.apply ? 1 : 0));
    return List.copyOf(operations);
  }
  public static void main(String[] args) throws Exception {
    for (int i = 0; i < 80; i++) items.add(switch (i % 3) {
      case 0 -> (Object) new EmitterFactory();
      case 1 -> new CustomCombatEntity(null);
      default -> new Key(i);
    });
    var first = semantics();
    for (boolean next : new boolean[]{!apply, apply}) {
      RemovalAgent.apply = next;
      RemovalAgent.transformed = 0;
      RemovalAgent.active.retransformClasses(ObjectRepository.class);
      var now = semantics();
      if (!now.equals(first)) throw new AssertionError("event order " + first.size() + "/" + now.size());
    }
    System.out.println("PASS collision-heavy equality, listener, snapshots, duplicate removal and iterators: "
        + first.size() + " operations");
  }
}
