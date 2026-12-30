package sh.kaden.crash.utils;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * ItemBuilder using the Adventure ItemMeta API (Paper 26.x). No legacy
 * string-name/lore code paths remain.
 */
public class ItemBuilder {

    private final ItemStack item;
    private ItemMeta meta;

    public ItemBuilder(final ItemStack item) {
        this.item = item.clone();
        this.meta = this.item.getItemMeta();
    }

    public ItemBuilder(final Material material) {
        this(new ItemStack(material));
    }

    public ItemStack build() {
        if (this.meta != null) {
            this.item.setItemMeta(this.meta);
        }
        return this.item;
    }

    private ItemMeta ensureMeta() {
        if (this.meta == null) {
            this.meta = Bukkit.getItemFactory().getItemMeta(this.item.getType());
        }
        return this.meta;
    }

    public ItemBuilder amount(final Integer amount) {
        this.item.setAmount(amount);
        return this;
    }

    public ItemBuilder name(final String name) {
        ensureMeta().displayName(LegacyComponentSerializer.legacyAmpersand().deserialize(name));
        return this;
    }

    public ItemBuilder name(final Component component) {
        ensureMeta().displayName(component);
        return this;
    }

    public ItemBuilder lore(final List<String> lines) {
        List<Component> components = new ArrayList<>(lines.size());
        for (String line : lines) {
            components.add(LegacyComponentSerializer.legacyAmpersand().deserialize(line));
        }
        ensureMeta().lore(components);
        return this;
    }

    public ItemBuilder loreComponent(final List<Component> lines) {
        ensureMeta().lore(new ArrayList<>(lines));
        return this;
    }

    public ItemBuilder loreAdd(final String... lines) {
        List<Component> lore = getLore(ensureMeta());
        for (String line : lines) {
            lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize(line));
        }
        ensureMeta().lore(lore);
        return this;
    }

    public ItemBuilder loreAdd(final Component... lines) {
        List<Component> lore = getLore(ensureMeta());
        lore.addAll(Arrays.asList(lines));
        ensureMeta().lore(lore);
        return this;
    }

    public ItemBuilder loreAdd(final List<Component> lines) {
        List<Component> lore = getLore(ensureMeta());
        lore.addAll(lines);
        ensureMeta().lore(lore);
        return this;
    }

    public ItemBuilder clearLore() {
        ensureMeta().lore(new ArrayList<>());
        return this;
    }

    public ItemBuilder loreRemoveLast() {
        List<Component> lore = getLore(ensureMeta());
        if (!lore.isEmpty()) {
            lore.remove(lore.size() - 1);
        }
        ensureMeta().lore(lore);
        return this;
    }

    public ItemBuilder flag(final ItemFlag flag) {
        ensureMeta().addItemFlags(flag);
        return this;
    }

    public ItemBuilder enchant(final Enchantment enchantment, final int level) {
        ensureMeta().addEnchant(enchantment, level, true);
        return this;
    }

    public static void setLore(final ItemMeta itemMeta, final List<Component> components) {
        itemMeta.lore(new ArrayList<>(components));
    }

    public static List<Component> getLore(final ItemMeta itemMeta) {
        if (!itemMeta.hasLore() || itemMeta.lore() == null) {
            return new ArrayList<>();
        }
        return new ArrayList<>(itemMeta.lore());
    }

    public static void setName(final ItemMeta itemMeta, final Component component) {
        itemMeta.displayName(component);
    }

    public static Component getName(final ItemMeta meta) {
        Component name = meta.displayName();
        return name == null ? Component.empty() : name;
    }
}
