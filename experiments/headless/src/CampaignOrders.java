import com.starsector.prepatcher.headless.core.CampaignSession.Action;
import com.starsector.prepatcher.headless.core.CampaignSession.Command;
import com.starsector.prepatcher.headless.core.CampaignSession.Message;
import com.starsector.prepatcher.headless.core.CampaignSession.Move;
import java.util.ArrayDeque;
import java.util.function.Function;

/** Explicit test-host inputs survive a sector reload. Only the session executes them. */
final class CampaignOrders {
  private final ArrayDeque<Command> commands = new ArrayDeque<>();
  private final ArrayDeque<Move> moves = new ArrayDeque<>();
  private final boolean notices = Boolean.getBoolean("acknowledgeNotices");

  CampaignOrders(int steps, Function<String, Command> parse) {
    String movement = System.getProperty("campaignMoves");
    if (movement != null) for (var entry : movement.split(";", -1)) {
      var args = entry.split(",", -1);
      if (args.length != 3) throw new IllegalArgumentException("Invalid movement order");
      var move = new Move(Integer.parseInt(args[0]), Float.parseFloat(args[1]), Float.parseFloat(args[2]));
      if (move.tick() > steps || !moves.isEmpty() && moves.getLast().tick() >= move.tick())
        throw new IllegalArgumentException("Invalid movement tick " + move.tick());
      moves.add(move);
    }
    String plan = System.getProperty("campaignCommands");
    if (plan != null) for (String id : plan.split(",", -1)) commands.add(parse.apply(id));
  }

  boolean acknowledge(Message message) {
    return notices && message.notice() && commands.peek() != Action.CONFIRM_MESSAGE
        && commands.peek() != Action.CANCEL_MESSAGE;
  }

  Command reply(boolean acknowledge) {
    return acknowledge ? Action.CONFIRM_MESSAGE : commands.poll();
  }

  Move move(int tick) {
    return !moves.isEmpty() && moves.peek().tick() == tick ? moves.remove() : null;
  }

  void finish() {
    if (!commands.isEmpty())
      throw new IllegalStateException("Campaign limit reached with pending commands " + commands);
    if (!moves.isEmpty())
      throw new IllegalStateException("Campaign stopped before an ordered move " + moves.getFirst());
  }
}
