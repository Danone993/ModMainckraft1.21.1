package ru.moldava.creditmod.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public final class CreditScreen extends Screen {
    public CreditScreen() {
        super(Text.literal("Кредитный кабинет"));
    }

    @Override
    protected void init() {
        int center = this.width / 2;
        int top = this.height / 2 - 70;
        int buttonWidth = 210;

        addDrawableChild(ButtonWidget.builder(Text.literal("Мои задолженности"), button -> runCommand("credit status"))
            .dimensions(center - buttonWidth / 2, top, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Игровое время"), button -> runCommand("credit time"))
            .dimensions(center - buttonWidth / 2, top + 26, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Список команд"), button -> runCommand("credit help"))
            .dimensions(center - buttonWidth / 2, top + 52, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Закрыть"), button -> close())
            .dimensions(center - buttonWidth / 2, top + 82, buttonWidth, 20).build());
    }

    private void runCommand(String command) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.getNetworkHandler() != null) {
            client.getNetworkHandler().sendChatCommand(command);
        }
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 98, 0xFFFFFF);
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("Клавиша J открывает этот кабинет. Настройка: Управление → Разное."),
            width / 2, height / 2 + 57, 0xAAAAAA);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
