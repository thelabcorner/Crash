package sh.kaden.crash.menu;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jspecify.annotations.NonNull;

/** Holder identifying a crash menu inventory; enables O(1) event routing. */
public final class CrashMenuHolder implements InventoryHolder {

    private Inventory inventory;

    void bind(final Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NonNull Inventory getInventory() {
        return inventory;
    }
}
