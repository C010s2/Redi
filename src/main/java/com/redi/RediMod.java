package com.redi;

import com.redi.config.AgentConfig;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redi —— 装在 MCphone 手机里的攻略向 AI 助手 App。
 *
 * <p>本模组没有服务端逻辑:App 通过 Java SPI 注册进 mcphone
 * (见 META-INF/services/com.november.mcphone.api.client.app.IPhoneApp)。
 * Agent 是一个带工具调用能力的通用 LLM 会话:查物品/配方/模组手册/联网攻略,
 * 把玩法、获取方式与操作步骤讲给玩家;只读代码与数据,永不修改。</p>
 */
@Mod(RediMod.MODID)
public final class RediMod {
    public static final String MODID = "redi";
    public static final Logger LOGGER = LoggerFactory.getLogger("redi");

    public RediMod() {
        IEventBus modBus = ModList.get().getModContainerById(MODID).orElseThrow(
                () -> new IllegalStateException("redi ModContainer 未就绪")).getEventBus();

        if (FMLEnvironment.dist.isClient()) {
            AgentConfig.get().load();
            // LLM 全链路插桩:每次调用摘要进游戏日志(原始字节在 config/redi/trace/)
            com.redi.llm.LlmClient.logHook = LOGGER::info;
            // 插件装载(cordis 风格:工具/服务/事件全部由插件装配,卸载即回滚)
            com.redi.plugin.PluginManager.loadAll();
            LOGGER.info("[redi] 插件装载完成: {}", com.redi.plugin.PluginManager.loadedIds());

            // 客户端游戏总线:捕获指令反馈聊天文本(send_command 用)
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    com.redi.tools.CommandFeedback::handleClientChat);

            // 退出存档兜底:断开连接(退服/退到标题)时立即保存会话
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    (net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut e)
                            -> com.redi.agent.ChatStore.saveCurrent());

            // 插件显化:ESC 暂停菜单里加「Agent 插件」按钮
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    (net.neoforged.neoforge.client.event.ScreenEvent.Init.Post e) -> {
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
    }
}
