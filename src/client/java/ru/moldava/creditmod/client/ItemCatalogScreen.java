package ru.moldava.creditmod.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

public final class ItemCatalogScreen extends Screen {
    private final Consumer<ItemStack> onSelect;
    private TextFieldWidget searchField;
    private List<Item> filtered = List.of();
    private int scrollRow = 0;
    private static final int COLUMNS = 9;
    // Larger native presentation gives high-resolution resource-pack item textures
    // more room and avoids shrinking every icon into a 16px vanilla slot.
    private static final int CELL = 30;
    private static final float ITEM_SCALE = 1.5f;
    private static final Set<String> CREATIVE_ONLY = Set.of(
        "minecraft:bedrock", "minecraft:barrier", "minecraft:command_block",
        "minecraft:chain_command_block", "minecraft:repeating_command_block",
        "minecraft:command_block_minecart", "minecraft:structure_block",
        "minecraft:structure_void", "minecraft:jigsaw", "minecraft:light",
        "minecraft:debug_stick", "minecraft:knowledge_book", "minecraft:spawner",
        "minecraft:end_portal_frame", "minecraft:end_portal", "minecraft:player_head",
        "minecraft:player_wall_head", "minecraft:petrified_oak_slab"
    );

    private static boolean isAvailableInSurvival(Item item) {
        String id = Registries.ITEM.getId(item).toString();
        return item != net.minecraft.item.Items.AIR && !CREATIVE_ONLY.contains(id)
            && !id.endsWith("_spawn_egg");
    }

    public ItemCatalogScreen(Consumer<ItemStack> onSelect) {
        super(Text.literal("Выбор предмета"));
        this.onSelect = onSelect;
    }

    @Override
    protected void init() {
        int left = width / 2 - (COLUMNS * CELL) / 2;
        searchField = new TextFieldWidget(textRenderer, left, 34, COLUMNS * CELL, 20, Text.literal("Поиск"));
        searchField.setPlaceholder(Text.literal("Поиск предметов..."));
        searchField.setChangedListener(value -> { scrollRow = 0; refreshItems(); });
        addDrawableChild(searchField);
        refreshItems();
        setInitialFocus(searchField);
    }

    private void refreshItems() {
        String query = searchField == null ? "" : searchField.getText().toLowerCase(Locale.ROOT).trim();
        List<Item> result = new ArrayList<>();
        for (Item item : Registries.ITEM) {
            if (!isAvailableInSurvival(item)) continue;
            String name = item.getName().getString().toLowerCase(Locale.ROOT);
            String id = Registries.ITEM.getId(item).toString().toLowerCase(Locale.ROOT);
            if (query.isEmpty() || name.contains(query) || id.contains(query)) result.add(item);
        }
        filtered = result;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // Opaque menu backdrop: avoid the vanilla world-blur shader behind this catalogue.
        context.fill(0, 0, width, height, 0xF010141B);
        int panelLeft = width / 2 - (COLUMNS * CELL) / 2 - 8;
        context.fill(panelLeft, 4, width / 2 + (COLUMNS * CELL) / 2 + 8, height - 4, 0xFF202833);
        context.fill(panelLeft, 4, width / 2 + (COLUMNS * CELL) / 2 + 8, 6, 0xFF60758A);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 12, 0xFFFFFF);
        int left = width / 2 - (COLUMNS * CELL) / 2;
        int top = 64;
        int rows = Math.max(1, (height - 100) / CELL);
        int start = scrollRow * COLUMNS;
        int end = Math.min(filtered.size(), start + rows * COLUMNS);
        for (int index = start; index < end; index++) {
            int local = index - start;
            int x = left + (local % COLUMNS) * CELL;
            int y = top + (local / COLUMNS) * CELL;
            context.fill(x, y, x + 28, y + 28, (mouseX >= x && mouseX < x + 28 && mouseY >= y && mouseY < y + 28)
                ? 0xFF777777 : 0xFF333333);
            context.getMatrices().push();
            context.getMatrices().translate(x + 2, y + 2, 0);
            context.getMatrices().scale(ITEM_SCALE, ITEM_SCALE, 1.0f);
            context.drawItem(new ItemStack(filtered.get(index)), 0, 0);
            context.getMatrices().pop();
        }
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("Найдено: " + filtered.size() + " • Наведи для названия • Колесо — прокрутка"),
            width / 2, height - 24, 0xE0E7EF);
        int hoveredIndex = hoveredItemIndex(mouseX, mouseY, top, rows);
        if (hoveredIndex >= 0 && hoveredIndex < filtered.size()) {
            context.drawItemTooltip(textRenderer, new ItemStack(filtered.get(hoveredIndex)), mouseX, mouseY);
        }
        super.render(context, mouseX, mouseY, delta);
    }

    private int hoveredItemIndex(int mouseX, int mouseY, int top, int rows) {
        int left = width / 2 - (COLUMNS * CELL) / 2;
        int start = scrollRow * COLUMNS;
        int visible = Math.min(rows * COLUMNS, filtered.size() - start);
        for (int local = 0; local < visible; local++) {
            int x = left + (local % COLUMNS) * CELL;
            int y = top + (local / COLUMNS) * CELL;
            if (mouseX >= x && mouseX < x + 28 && mouseY >= y && mouseY < y + 28) return start + local;
        }
        return -1;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0) return false;
        int left = width / 2 - (COLUMNS * CELL) / 2;
        int top = 64;
        int rows = Math.max(1, (height - 100) / CELL);
        int visible = rows * COLUMNS;
        int start = scrollRow * COLUMNS;
        for (int local = 0; local < Math.min(visible, filtered.size() - start); local++) {
            int x = left + (local % COLUMNS) * CELL;
            int y = top + (local / COLUMNS) * CELL;
            if (mouseX >= x && mouseX < x + 28 && mouseY >= y && mouseY < y + 28) {
                onSelect.accept(new ItemStack(filtered.get(start + local)));
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int rows = Math.max(1, (height - 100) / CELL);
        int maxRows = Math.max(0, (filtered.size() + COLUMNS - 1) / COLUMNS - rows);
        scrollRow = Math.max(0, Math.min(maxRows, scrollRow - (int) Math.signum(verticalAmount) * 3));
        return true;
    }

    @Override
    public boolean shouldPause() { return false; }
}
