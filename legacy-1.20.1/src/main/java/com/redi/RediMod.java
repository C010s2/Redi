package com.redi;

import com.redi.craft.HudOverlay;
import com.redi.config.AgentConfig;
import com.redi.net.ModNetworking;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redi —— 装在 MCphone 手机里的通用 AI 助手 App(Forge 1.20.1 移植版)。
 *
 * <p>本模组没有服务端以外的入口:App 通过 Java SPI 注册进 mcphone
 * (见 META-INF/services/com.november.mcphone.api.client.app.IPhoneApp)。
 * Agent 是一个带工具调用能力的通用 LLM 会话,所有“动作”都通过通用工具
 * 在游戏运行时内以玩家身份完成;它只读取代码与数据,永不修改。</p>
 */
@Mod(RediMod.MODID)
public final class RediMod {
    public static final String MODID = "redi";
    public static final Logger LOGGER = LoggerFactory.getLogger("redi");

    public RediMod() {
        // Forge 1.20.1:MOD 事件总线从 FMLJavaModLoadingContext 取
        var modBus = FMLJavaModLoadingContext.get().getModEventBus();

        if (FMLEnvironment.dist == Dist.CLIENT) {
            AgentConfig.get().load();
            // LLM 全链路插桩:每次调用摘要进游戏日志(原始字节在 config/redi/trace/)
            com.redi.llm.LlmClient.logHook = LOGGER::info;
            // 插件装载(cordis 风格:工具/服务/事件全部由插件装配,卸载即回滚)
            com.redi.plugin.PluginManager.loadAll();
            LOGGER.info("[redi] 插件装载完成: {}", com.redi.plugin.PluginManager.loadedIds());

            // === 合成 HUD 浮层注册(仅客户端,MOD 总线)===
            // Forge 1.20.1 API:RegisterGuiOverlaysEvent#registerAboveAll(String, IGuiOverlay);
            // IGuiOverlay#render(ForgeGui, GuiGraphics, float partialTick, int screenWidth, int screenHeight)
            modBus.addListener(RediMod::registerCraftHud);

            // 客户端游戏总线:捕获指令反馈聊天文本(send_command 用)
            MinecraftForge.EVENT_BUS.addListener(com.redi.tools.CommandFeedback::handleClientChat);

            // 退出存档兜底:断开连接(退服/退到标题)时立即保存会话
            MinecraftForge.EVENT_BUS.addListener(
                    (net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut e)
                            -> com.redi.agent.ChatStore.saveCurrent());

            // 插件显化:ESC 暂停菜单里加「Agent 插件」按钮
            MinecraftForge.EVENT_BUS.addListener(
                    (net.minecraftforge.client.event.ScreenEvent.Init.Post e) -> {
                        if (e.getScreen() instanceof net.minecraft.client.gui.screens.PauseScreen) {
                            e.addListener(net.minecraft.client.gui.components.Button.builder(
                                            net.minecraft.network.chat.Component.literal("Agent 插件"),
                                            b -> e.getScreen().getMinecraft().setScreen(
                                                    new com.redi.client.AgentPluginsScreen(e.getScreen())))
                                    .bounds(8, 8, 96, 20)
                                    .build());
                        }
                    });

            LOGGER.info("[redi] Redi App 已就绪(在手机主屏打开「Redi」)");
        }

        // === 服务端基建注册(两侧执行) ===
        ModNetworking.register(modBus);
        LOGGER.info("[redi] 服务端基建已注册(虚拟工作台菜单 / 虚拟熔炉会话 / 冶炼同步)");
    }

    /**
     * RegisterGuiOverlaysEvent 处理器:注册合成 HUD 浮层到「所有原生层之上」。
     */
    private static void registerCraftHud(RegisterGuiOverlaysEvent event) {
        event.registerAboveAll("craft_hud", HudOverlay.INSTANCE);
    }
}
