package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.ExposureLedger.Intent;

import java.nio.file.Path;
import java.util.List;

/** Disposable child JVM. Halt without close or shutdown hooks at either side of commit. */
public final class CrashWriter {
    private CrashWriter() {
    }

    public static void main(String[] args) throws Exception {
        LocalStore store = new LocalStore(Path.of(args[0]));
        Fence fence = new Fence(args[1], "A", 1);
        if (args[2].equals("partial")) {
            Transactions.fenced(store, fence, c -> {
                Transactions.change(c, "UPDATE rb_budget SET held=held+1 WHERE book_id=? AND budget_id=?",
                        fence.book(), "gpu");
                Runtime.getRuntime().halt(73);
                return null;
            });
        } else {
            var ledger = new ExposureLedger(store, fence);
            var intent = new Intent("test", "binding", List.of(
                    new Charge("gpu", "work", 1), new Charge("tokens", "token", 1)));
            ledger.reserve(intent);
            Runtime.getRuntime().halt(73);
        }
    }
}
