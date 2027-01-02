package com.starsector.prepatcher.agent;

import static com.fs.starfarer.api.StarsectorPrepatcherHyperspaceHooks.clearDistantCells;
import static com.fs.starfarer.api.StarsectorPrepatcherHyperspaceHooks.copyStormColumns;

import java.util.Arrays;

/** Compare the bulk clear with RC10's per-cell predicate, including signed int wraparound. */
public final class StormGridCheck {
    private static void clear(int left, int right, int bottom, int top, int pad) {
        int[][] tiles = new int[11][9];
        String[][] active = new String[12][10]; // Extra row and column must stay untouched.
        for (var column : active) Arrays.fill(column, "live");
        int resume = clearDistantCells(left - pad, tiles, active, left, right, bottom, top, pad);
        if (resume < tiles.length && resume <= right + pad)
            throw new AssertionError("Unexpected fallback at column " + resume);
        for (int x = 0; x < active.length; x++) {
            for (int y = 0; y < active[x].length; y++) {
                boolean visited = x < tiles.length && y < tiles[0].length
                        && x >= left - pad && x <= right + pad && y >= bottom - pad && y <= top + pad;
                boolean distant = x < left || x > right || y < bottom || y > top;
                if ((active[x][y] == null) != (visited && distant))
                    throw new AssertionError("Cell " + x + "," + y + " bounds "
                            + Arrays.toString(new int[]{left, right, bottom, top, pad}));
            }
        }
    }

    public static void main(String[] args) {
        int[][] spans = {{-2, 2}, {3, 6}, {8, 11}, {6, 5}, {Integer.MIN_VALUE, 1},
                {5, Integer.MAX_VALUE - 1}, {5, Integer.MAX_VALUE}};
        for (var x : spans) for (var y : spans) for (int pad : new int[]{0, 1, 3, Integer.MAX_VALUE})
            clear(x[0], x[1], y[0], y[1], pad);

        String[][] ragged = {{"a"}, {"b"}, null, {"d"}};
        int resume = clearDistantCells(-1, new int[4][1], ragged, 1, 1, 0, 0, 2);
        if (resume != 2 || ragged[0][0] != null || ragged[1][0] == null || ragged[3][0] == null)
            throw new AssertionError("Incorrect prefix before malformed column");

        // With no inner iterations RC10 never reads a source column.
        int[][] empty = {new int[0], null};
        if (copyStormColumns(0, null, empty) != empty.length)
            throw new AssertionError("Empty column copy");
        System.out.println("PASS storm grid clipping, overflow, fallback and zero height");
    }
}
