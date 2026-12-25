package ru.moldava.creditmod.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import ru.moldava.creditmod.CreditNetworking;

public final class NpcCreditScreen extends Screen {
    private final String organization;
    private final boolean bank;
    private TextFieldWidget amountField;

    public NpcCreditScreen(String organization, boolean bank) {
        super(Text.literal(bank ? "Банковский кабинет" : "Микрофинансовый кабинет"));
        this.organization = organization;
        this.bank = bank;
    }

    @Override
    protected void init() {
        int center = width / 2;
        int top = height / 2 - 62;
        amountField = new TextFieldWidget(textRenderer, center - 90, top, 180, 20, Text.literal("Количество"));
        amountField.setMaxLength(7);
        amountField.setText("1");
        addDrawableChild(amountField);

        addDrawableChild(ButtonWidget.builder(Text.literal("Взять займ"), button -> submit(0))
            .dimensions(center - 90, top + 32, 180, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Погасить долг"), button -> submit(1))
            .dimensions(center - 90, top + 58, 180, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Закрыть"), button -> close())
            .dimensions(center - 90, top + 88, 180, 20).build());
        setInitialFocus(amountField);
    }

    private void submit(int action) {
        try {
            int amount = Integer.parseInt(amountField.getText().trim());
            ClientPlayNetworking.send(new CreditNetworking.CreditActionPayload(organization, amount, action));
        } catch (NumberFormatException ignored) {
            amountField.setText("1");
        }
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        int center = width / 2;
        context.drawCenteredTextWithShadow(textRenderer, title, center, height / 2 - 104, 0xFFFFFF);
        context.drawCenteredTextWithShadow(textRenderer, Text.literal("Организация: " + organization),
            center, height / 2 - 86, 0xAAAAAA);
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal(bank ? "Кредит: до трёх стаков; +50% каждые 3 игровых дня."
                : "Микрозайм: до четверти стака; +100% за игровые сутки."),
            center, height / 2 - 78 + 18, 0xAAAAAA);
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("В основной руке должен быть строительный блок."),
            center, height / 2 + 57, 0x888888);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() { return false; }
}
