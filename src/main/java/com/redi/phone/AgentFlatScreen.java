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
 * 「Redi」平铺模式:手机机身居中,聊天/设置/历史面板画在手机屏幕里。
 * 不遮世界、不进手机全屏。mcphone 侧 {@link AgentApp#openPage()} 返回 null,
 * launchApp 回退调 {@link AgentApp#onPress()},由它 {@code setScreen} 本屏(主线程)。
 *
 * <p>本屏只保留攻略助手本体:聊天、设置、历史。虚拟工作台/熔炉面板
 * 与自动合成/冶炼链路已移除(定位是攻略与知识助手)。</p>
 */
public final class AgentFlatScreen extends Screen {

    /** 聊天面板底:深藏青半透明(不遮世界;聊天/设置面板沿用既有深色主题)。 */
    private static final int PANEL_FILL = 0xC0101420;
    /** 聊天面板 1px 描边。 */
    private static final int PANEL_EDGE = 0xFF3A4A66;
    /** 手机机身尺寸(复刻 mcphone 观感:136x216,屏幕 120x200)。 */
    private static final int BODY_W = 136;
    private static final int BODY_H = 216;
    private static final int SCREEN_W = 120;
    /** 内容区高度 = 200(屏幕)- 10(状态栏)- 14(导航条)。 */
    private static final int SCREEN_H = 176;

    // ---- PhoneCanvas 体系视图 ----
    private final ChatView chat = new ChatView(this::showSettings, this::showHistory);
    private final SettingsView settings = new SettingsView(this::showChat);
    private final HistoryView history = new HistoryView(this::showChat);
    private boolean inSettings = false;
    private boolean inHistory = false;

    /** 原版移动键(每帧透传 setDown 用),init() 时从 options 收集。 */
    private KeyMapping[] movementKeys;

    /** 本次游戏启动是否已自动恢复过上次的会话(静态:每次开屏都是新 Screen 实例,标志须跨实例)。 */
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
        // 重进游戏:本次启动首次打开助手且当前没有任何聊天记录时,
        // 自动载入最近一次保存的会话(= 玩家上次退出时的会话,含模型上下文)
        if (!autoRestoredLaunch) {
            autoRestoredLaunch = true;
            if (com.redi.agent.ChatModel.get().snapshot().isEmpty()) {
                com.redi.agent.ChatStore.loadLatest();
            }
        }
    }

    /** 屏幕被替换/关闭:松开透传键防"关面板后仍走路",并保存会话。 */
    @Override
    public void removed() {
        super.removed();
        if (movementKeys != null) {
            for (KeyMapping km : movementKeys) {
                km.setDown(false);
            }
        }
        com.redi.RediMod.LOGGER.info("[redi] 平铺 removed(关闭/切屏)");
        com.redi.agent.ChatStore.saveCurrent(); // 关屏自动存档(空会话不落盘)
    }

    /** 平铺模式:打开游戏菜单不会暂停。 */
    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 平铺核心:不画全屏遮罩/模糊——世界、方块、物品栏照常透出。 */
    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        // 空:聊天面板底色由 render 按矩形自画
    }

    // ---------------------------------------------------------------- 渲染

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        layout();

        // 手机机身:直接复用 mcphone 的 PhoneChassis(带玩家已装皮肤/状态栏/导航条)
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

    /** 一块面板:scissor 到面板矩形内渲染对应视图(canvas 按面板矩形与实时鼠标构造)。 */
    private void renderPanel(GuiGraphics g, int px, int py, int pw, int ph,
            int mouseX, int mouseY, float partialTick, Consumer<PhoneCanvas> view) {
        g.enableScissor(px, py, px + pw, py + ph);
        view.accept(new PhoneCanvas(g, font, px, py, pw, ph, mouseX, mouseY, partialTick, FlatStyle.INSTANCE));
        g.disableScissor();
    }

    /** 每帧重算面板矩形(窗口 resize 由 Screen.init 重跑兜底,这里按当前 width/height 居中)。 */
    private void layout() {
        // 手机机身几何同 PhoneScreen.render:锚点 = 居中后再 +8(机身画在锚点外扩 8px 处)
        bodyX = (width - BODY_W) / 2 + 8;
        bodyY = Math.max(2, (height - BODY_H) / 2 + 8);
        chatX = bodyX;
        chatY = bodyY + 10; // 顶部 10px 是状态栏(时间),内容从 +10 起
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
        chat.focusInput(); // 把键盘焦点交回聊天输入框
    }

    // ---------------------------------------------------------------- 面板命中

    private boolean inChat(double mx, double my) {
        return Widgets.hit(mx, my, chatX, chatY, SCREEN_W, SCREEN_H);
    }

    // ---------------------------------------------------------------- 鼠标路由

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 手机导航栏(◁ 返回 / ○ 主屏 / □ 多任务):◁ 与 ○ = 收起平铺回桌面,□ 无动作。
        // 注意 hitTestNavBar 在导航区外返回 NavButton.NONE(非 null!),必须显式排除。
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

    /**
     * 滚轮:聊天面板内翻历史/模型列表;面板之外转发原版热键栏滚动。
     * 方向对齐原版 swapPaint:{@code selected -= signum(k)},再用 Mth.clamp 收在 0..8。
     */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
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
            // 设置表单期间不透传热键与移动(防边填 API Key 边走动)
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        // 打字模式:聊天输入框持有焦点 → 其余按键全吞
        if (chat.isInputFocused()) {
            return true;
        }

        // 数字 1..9 → 快捷栏槽位 0..8
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9 && minecraft.player != null) {
            minecraft.player.getInventory().selected = keyCode - GLFW.GLFW_KEY_1;
            return true;
        }

        // 移动键透传:返回 false 不消费,玩家可以边开着面板边走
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
