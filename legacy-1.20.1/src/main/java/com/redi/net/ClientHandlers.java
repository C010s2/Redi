package com.redi.net;

import com.redi.RediMod;
import com.redi.menu.VirtualCraftMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * 客户端专用包处理器。单独成类,保证专用服务端不会因为
 * {@link ModNetworking} 里出现客户端类型而在类校验阶段失败;
 * 本类只会在客户端真正收到 S→C 包时被加载。
 */
final class ClientHandlers {

    private static final int GRID_SLOTS = 9;

    private ClientHandlers() {
    }

    /** 收到虚拟工作台快照 → 构造同 containerId 的菜单挂到玩家身上。 */
    static void openVirtualWorkbench(ModNetworking.OpenVirtualWorkbench payload) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player != null) {
            RediMod.LOGGER.info("[redi] C:收到工作台同步 containerId={},格数={}",
                    payload.containerId(), payload.grid().size());
            VirtualCraftMenu menu = new VirtualCraftMenu(payload.containerId(), player.getInventory());
            player.containerMenu = menu;
            List<ItemStack> grid = payload.grid();
            for (int i = 0; i < grid.size() && i < GRID_SLOTS; i++) {
                menu.getSlot(i + 1).set(grid.get(i));
            }
        }
    }

    /** 收到冶炼状态快照 → 落 volatile 视图。 */
    static void smeltSync(ModNetworking.SmeltStateSync payload) {
        SmeltClientState.set(new SmeltClientState.SmeltView(
                payload.inputId(), payload.inputCount(),
                payload.fuelId(), payload.fuelCount(),
                payload.outputId(), payload.outputCount(),
                payload.progressTicks(), payload.totalTicks(),
                payload.active(), payload.done(), payload.message()));
    }
}
