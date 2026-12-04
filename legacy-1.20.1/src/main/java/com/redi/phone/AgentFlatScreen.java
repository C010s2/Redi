package com.redi.phone;

import com.november.mcphone.api.client.ui.PhoneCanvas;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;

/**
 * 「Redi」平铺模式(Forge 1.20.1):手机机身居中,聊天/设置/历史面板画在手机屏幕里。
 * 不遮世界、不进手机全屏。mcphone 侧 {@link AgentApp#openPage()} 返回 null,
 * launchApp 回退调 {@link AgentApp#onPress()},由它 {@code setScreen} 本屏(主线程)。
 *
 * <p>本屏只保留攻略助手本体:聊天、设置、历史。虚拟工作台/熔炉面板
 * 与自动合成/冶炼链路已移除(定位是攻略与知识助手)。</p>
 */
public final class AgentFlatScreen extends Screen {

    private static final int BODY_W = 136;
    private static final int BODY_H = 216;
    private static final int SCREEN_W = 120;
    /** 内容区高度 = 200(屏幕)- 10(状态栏)- 14(导航条)。 */
    private static final int SCREEN_H = 176;

    private final ChatView chat = new ChatView(this::showSettings, this::showHistory);
    private final SettingsView settings = new SettingsView(this::showChat);
    private final HistoryView history = new HistoryView(this::showChat);
    private boolean inSettings = false;
    private boolean inHistory = false;

    private KeyMapping[] movementKeys;
    private static boolean autoRestoredLaunch = false;

    private int bodyX, bodyY;
    private int chatX, chatY;

    public AgentFlatScreen() {
        super(Component.literal("Redi"));
    }

    // ---------------------------------------------------------------- 生命周期

    @Override
    protected void init() {
        movementKeys = new KeyMapping[] {
                minecraft.options.keyUp,
                minecraft.options.keyDown,
                minecraft.options.keyLeft,
                minecraft.options.keyRight,
                minecraft.options.keyJump,
                minecraft.options.keyShift,
                minecraft.options.keySprint,
        };
        if (!autoRestoredLaunch) {
            autoRestoredLaunch = true;
            if (com.redi.agent.ChatModel.get().snapshot().isEmpty()) {
                com.redi.agent.ChatStore.loadLatest();
            }
        }
    }

    @Override
    public void removed() {
        super.removed();
        if (movementKeys != null) {
            for (KeyMapping km : movementKeys) {
                km.setDown(false);
            }
        }
        com.redi.RediMod.LOGGER.info("[redi] 平铺 removed(关闭/切屏)");
        com.redi.agent.ChatStore.saveCurrent();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 平铺核心:不画全屏遮罩/模糊。 */
    @Override
    public void renderBackground(GuiGraphics guiGraphics) {
        // 空
    }

    // ---------------------------------------------------------------- 渲染

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        layout();

        var metrics = com.november.mcphone.core.client.DeviceMetrics.PHONE;
        com.november.mcphone.core.client.PhoneChassis.drawFrame(guiGraphics, bodyX, bodyY,
                metrics.screenW(), metrics.screenH(), metrics);
        com.november.mcphone.core.client.PhoneChassis.drawScreenBackground(guiGraphics, bodyX, bodyY,
                metrics.screenW(), metrics.screenH());
        com.november.mcphone.core.client.PhoneChassis.drawStatusBar(guiGraphics, font, bodyX, bodyY, metrics);
        renderPanel(guiGraphics, chatX, chatY, SCREEN_W, SCREEN_H, mouseX, mouseY, partialTick,
                inHistory ? history::render
                        : inSettings ? settings::render : chat::render);
        com.november.mcphone.core.client.PhoneChassis.drawNavBar(guiGraphics, font, bodyX, bodyY,
                metrics, mouseX, mouseY);
    }

    private void renderPanel(GuiGraphics g, int px, int py, int pw, int ph,
            int mouseX, int mouseY, float partialTick, Consumer<PhoneCanvas> view) {
        g.enableScissor(px, py, px + pw, py + ph);
        view.accept(new PhoneCanvas(g, font, px, py, pw, ph, mouseX, mouseY, partialTick, FlatStyle.INSTANCE));
        g.disableScissor();
    }

    private void layout() {
        bodyX = (width - BODY_W) / 2 + 8;
        bodyY = Math.max(2, (height - BODY_H) / 2 + 8);
        chatX = bodyX;
        chatY = bodyY + 10;
    }

    // ---------------------------------------------------------------- 状态切换

    private void showSettings() {
        inSettings = true;
        inHistory = false;
    }

    private void showHistory() {
        inSettings = false;
        inHistory = true;
        history.reload();
    }

    private void showChat() {
        inSettings = false;
        inHistory = false;
        chat.focusInput();
    }

    private boolean inChat(double mx, double my) {
        return Widgets.hit(mx, my, chatX, chatY, SCREEN_W, SCREEN_H);
    }

    // ---------------------------------------------------------------- 鼠标路由

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        var nav = com.november.mcphone.core.client.PhoneChassis.hitTestNavBar(mouseX, mouseY, chatX, chatY,
                com.november.mcphone.core.client.DeviceMetrics.PHONE);
        if (nav != null && nav != com.november.mcphone.core.client.PhoneChassis.NavButton.NONE) {
            com.redi.RediMod.LOGGER.info("[redi] 导航栏点击: {}", nav);
            if (nav == com.november.mcphone.core.client.PhoneChassis.NavButton.BACK
                    || nav == com.november.mcphone.core.client.PhoneChassis.NavButton.HOME) {
                onClose();
            }
            return true;
        }
        if (inChat(mouseX, mouseY)) {
            if (inHistory) {
                return history.mouseClicked(mouseX, mouseY, button);
            }
            return inSettings
                    ? settings.mouseClicked(mouseX, mouseY, button)
                    : chat.mouseClicked(mouseX, mouseY, button);
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 滚轮:聊天面板内翻历史/模型列表;面板之外转发原版热键栏滚动。 */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
        if (inChat(mouseX, mouseY)) {
            if (inHistory) {
                return history.mouseScrolled(scrollY);
            }
            return inSettings
                    ? settings.mouseScrolled(scrollY)
                    : chat.mouseScrolled(mouseX, mouseY, scrollY);
        }
        if (minecraft.player != null && scrollY != 0.0) {
            var inv = minecraft.player.getInventory();
            inv.selected = Mth.clamp(inv.selected - (int) Math.signum(scrollY), 0, 8);
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- 键盘路由

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        boolean consumed = inSettings
                ? settings.keyPressed(keyCode, scanCode, modifiers)
                : chat.keyPressed(keyCode, scanCode, modifiers);
        if (consumed) {
            return true;
        }
        if (inSettings) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (chat.isInputFocused()) {
            return true;
        }

        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9 && minecraft.player != null) {
            minecraft.player.getInventory().selected = keyCode - GLFW.GLFW_KEY_1;
            return true;
        }

        if (movementKeys != null) {
            for (KeyMapping km : movementKeys) {
                if (km.matches(keyCode, scanCode)) {
                    km.setDown(true);
                    return false;
                }
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (movementKeys != null) {
            for (KeyMapping km : movementKeys) {
                if (km.matches(keyCode, scanCode)) {
                    km.setDown(false);
                }
            }
        }
        return false;
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        return inSettings
                ? settings.charTyped(codePoint, modifiers)
                : chat.charTyped(codePoint, modifiers);
    }
}
