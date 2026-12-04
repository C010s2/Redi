package com.redi.plugin.builtin;

import com.redi.plugin.AgentContext;
import com.redi.plugin.AgentPlugin;
import com.redi.tools.SendChatTool;
import com.redi.tools.SendCommandTool;

/**
 * 行动插件:以玩家身份发消息 / 执行指令(攻略助手的辅助能力)。
 * 行动类不参与取证优先级分层,但受系统提示词硬性规则约束(禁止破坏性操作)。
 * 自动化合成/冶炼已移除——本模组定位是攻略与知识助手,不代替玩家做生产操作。
 */
public final class ActionToolsPlugin implements AgentPlugin {
    @Override
    public String id() {
        return "action-tools";
    }

    @Override
    public void setup(AgentContext ctx) {
        ctx.tool(new SendChatTool());
        ctx.tool(new SendCommandTool());
    }
}
