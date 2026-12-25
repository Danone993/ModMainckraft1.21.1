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
import java.util.function.Consumer;

public final class ItemCatalogScreen extends Screen {
    private final Consumer<ItemStack> onSelect;
    private TextFieldWidget searchField;
    private List<Item> filtered = List.of();
    private int scrollRow = 0;
    private static final int COLUMNS = 9;
    private static final int CELL = 22;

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
            if (item == net.minecraft.item.Items.AIR) continue;
            String name = item.getName().getString().toLowerCase(Locale.ROOT);
            String id = Registries.ITEM.getId(item).toString().toLowerCase(Locale.ROOT);
            if (query.isEmpty() || name.contains(query) || id.contains(query)) result.add(item);
        }
        filtered = result;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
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
            context.fill(x, y, x + 20, y + 20, (mouseX >= x && mouseX < x + 20 && mouseY >= y && mouseY < y + 20)
                ? 0xFF777777 : 0xFF333333);
            context.drawItem(new ItemStack(filtered.get(index)), x + 2, y + 2);
        }
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("Найдено предметов: " + filtered.size() + " • Колесо мыши — прокрутка"),
            width / 2, height - 24, 0xAAAAAA);
        super.render(context, mouseX, mouseY, delta);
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
            if (mouseX >= x && mouseX < x + 20 && mouseY >= y && mouseY < y + 20) {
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
