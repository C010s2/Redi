package com.redi.net;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.redi.RediMod;
import com.redi.menu.VirtualCraftMenu;
import com.redi.menu.VirtualSmelter;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

/**
 * 服务端基建的注册与网络契约入口(客户端工具层只依赖本类静态方法
 * openVirtualCraft/requestSmelt/cancelSmelt/collectSmelt 与 {@link SmeltClientState})。
 *
 * <p><b>1.20.1 移植说明:</b>传输层由 NeoForge 的 CustomPacketPayload/StreamCodec
 * 改为 Forge 1.20.1 的 SimpleChannel(FriendlyByteBuf 手写编解码),语义与包序不变:
 * 虚拟工作台仍走「服务端直接赋值 containerMenu + 自定义 S→C 包」,
 * 绕过 1.20.1 中未注册 Screen 的 MenuType 无法在客户端建立 containerMenu 的限制。</p>
 */
public final class ModNetworking {

    /** 网格槽位布局与原版 CraftingMenu 一致:结果槽 0,3x3 网格 1..9。 */
    private static final int GRID_SLOTS = 9;

    /** 网络协议版本(客户端/服务端必须一致)。 */
    private static final String PROTOCOL = "1";

    /** 自维护 containerId 计数(vanilla 为 containerCounter % 100 + 1,本计数从 101 起)。 */
    private static final AtomicInteger VIRTUAL_MENU_IDS = new AtomicInteger(100);

    /** Forge 1.20.1 SimpleChannel。 */
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(RediMod.MODID, "main"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals);

    // ===================== 菜单注册(DeferredRegister,MOD 总线) =====================

    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, RediMod.MODID);

    public static final RegistryObject<MenuType<VirtualCraftMenu>> VIRTUAL_CRAFT_MENU =
            MENUS.register("virtual_craft",
                    () -> IForgeMenuType.create((id, inv, buf) -> new VirtualCraftMenu(id, inv)));

    // ===================== 包定义(record + 手写编解码) =====================

    /** C→S:请求打开虚拟工作台菜单(空体)。 */
    public record OpenVirtualCraft() {
    }

    /** S→C:虚拟工作台已打开 —— 携带 containerId 与持久网格 9 槽(槽 1..9)快照。 */
    public record OpenVirtualWorkbench(int containerId, List<ItemStack> grid) {
        public static OpenVirtualWorkbench of(int containerId, AbstractContainerMenu menu) {
            List<ItemStack> grid = new ArrayList<>(GRID_SLOTS);
            for (int i = 1; i <= GRID_SLOTS && i < menu.slots.size(); i++) {
                grid.add(menu.getSlot(i).getItem().copy());
            }
            return new OpenVirtualWorkbench(containerId, List.copyOf(grid));
        }
    }

    /** C→S:请求冶炼。count <= 0 表示「有多少炼多少」,服务端按背包存量截断。 */
    public record SmeltRequest(String itemId, int count) {
    }

    /** C→S:取消当前冶炼会话(原料燃料返还背包)。 */
    public record SmeltCancel() {
    }

    /** C→S:收取虚拟熔炉产物槽堆积的产物。 */
    public record CollectSmelt() {
    }

    /** S→C:冶炼状态同步,字段与 {@link SmeltClientState.SmeltView} 一一对应。 */
    public record SmeltStateSync(String inputId, int inputCount, String fuelId, int fuelCount,
            String outputId, int outputCount, int progressTicks, int totalTicks,
            boolean active, boolean done, String message) {
    }

    // ===================== 编解码 =====================

    private static void encodeOpenCraft(OpenVirtualCraft p, FriendlyByteBuf buf) {
    }

    private static OpenVirtualCraft decodeOpenCraft(FriendlyByteBuf buf) {
        return new OpenVirtualCraft();
    }

    private static void encodeOpenWorkbench(OpenVirtualWorkbench p, FriendlyByteBuf buf) {
        buf.writeVarInt(p.containerId());
        buf.writeCollection(p.grid(), FriendlyByteBuf::writeItem);
    }

    private static OpenVirtualWorkbench decodeOpenWorkbench(FriendlyByteBuf buf) {
        int id = buf.readVarInt();
        List<ItemStack> grid = buf.readCollection(ArrayList::new, FriendlyByteBuf::readItem);
        return new OpenVirtualWorkbench(id, grid);
    }

    private static void encodeSmeltRequest(SmeltRequest p, FriendlyByteBuf buf) {
        buf.writeUtf(p.itemId());
        buf.writeVarInt(p.count());
    }

    private static SmeltRequest decodeSmeltRequest(FriendlyByteBuf buf) {
        return new SmeltRequest(buf.readUtf(), buf.readVarInt());
    }

    private static void encodeUnit(Object p, FriendlyByteBuf buf) {
    }

    private static SmeltCancel decodeSmeltCancel(FriendlyByteBuf buf) {
        return new SmeltCancel();
    }

    private static CollectSmelt decodeCollectSmelt(FriendlyByteBuf buf) {
        return new CollectSmelt();
    }

    private static void encodeSmeltSync(SmeltStateSync p, FriendlyByteBuf buf) {
        buf.writeUtf(p.inputId());
        buf.writeVarInt(p.inputCount());
        buf.writeUtf(p.fuelId());
        buf.writeVarInt(p.fuelCount());
        buf.writeUtf(p.outputId());
        buf.writeVarInt(p.outputCount());
        buf.writeVarInt(p.progressTicks());
        buf.writeVarInt(p.totalTicks());
        buf.writeBoolean(p.active());
        buf.writeBoolean(p.done());
        buf.writeUtf(p.message());
    }

    private static SmeltStateSync decodeSmeltSync(FriendlyByteBuf buf) {
        return new SmeltStateSync(buf.readUtf(), buf.readVarInt(),
                buf.readUtf(), buf.readVarInt(),
                buf.readUtf(), buf.readVarInt(),
                buf.readVarInt(), buf.readVarInt(),
                buf.readBoolean(), buf.readBoolean(),
                buf.readUtf());
    }

    // ===================== 契约:客户端工具层调用 =====================

    public static void openVirtualCraft() {
        CHANNEL.sendToServer(new OpenVirtualCraft());
    }

    public static void requestSmelt(String itemId, int count) {
        CHANNEL.sendToServer(new SmeltRequest(itemId, count));
    }

    public static void cancelSmelt() {
        CHANNEL.sendToServer(new SmeltCancel());
    }

    public static void collectSmelt() {
        CHANNEL.sendToServer(new CollectSmelt());
    }

    /** S→C 发送(仅供服务端会话 VirtualSmelter 调用)。 */
    public static void sendSmeltStateSync(ServerPlayer player, SmeltStateSync payload) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), payload);
    }

    // ===================== 注册(RediMod 构造器两侧调用) =====================

    private static boolean registered = false;

    public static void register(IEventBus modBus) {
        if (registered) {
            return;
        }
        registered = true;

        MENUS.register(modBus);

        // 0: OpenVirtualCraft  C→S
        CHANNEL.messageBuilder(OpenVirtualCraft.class, 0)
                .encoder(ModNetworking::encodeOpenCraft)
                .decoder(ModNetworking::decodeOpenCraft)
                .consumerMainThread((msg, ctxSupplier) -> handleOpenVirtualCraft(msg, ctxSupplier.get()))
                .add();
        // 1: OpenVirtualWorkbench  S→C
        CHANNEL.messageBuilder(OpenVirtualWorkbench.class, 1)
                .encoder(ModNetworking::encodeOpenWorkbench)
                .decoder(ModNetworking::decodeOpenWorkbench)
                .consumerMainThread((msg, ctxSupplier) -> handleOpenVirtualWorkbench(msg))
                .add();
        // 2: SmeltRequest  C→S
        CHANNEL.messageBuilder(SmeltRequest.class, 2)
                .encoder(ModNetworking::encodeSmeltRequest)
                .decoder(ModNetworking::decodeSmeltRequest)
                .consumerMainThread((msg, ctxSupplier) -> handleSmeltRequest(msg, ctxSupplier.get()))
                .add();
        // 3: SmeltCancel  C→S
        CHANNEL.messageBuilder(SmeltCancel.class, 3)
                .encoder(ModNetworking::encodeUnit)
                .decoder(ModNetworking::decodeSmeltCancel)
                .consumerMainThread((msg, ctxSupplier) -> handleSmeltCancel(ctxSupplier.get()))
                .add();
        // 4: CollectSmelt  C→S
        CHANNEL.messageBuilder(CollectSmelt.class, 4)
                .encoder(ModNetworking::encodeUnit)
                .decoder(ModNetworking::decodeCollectSmelt)
                .consumerMainThread((msg, ctxSupplier) -> handleSmeltCollect(ctxSupplier.get()))
                .add();
        // 5: SmeltStateSync  S→C
        CHANNEL.messageBuilder(SmeltStateSync.class, 5)
                .encoder(ModNetworking::encodeSmeltSync)
                .decoder(ModNetworking::decodeSmeltSync)
                .consumerMainThread((msg, ctxSupplier) -> handleSmeltSync(msg))
                .add();

        // 冶炼会话 tick + 玩家登入登出持久化:Forge 游戏总线
        MinecraftForge.EVENT_BUS.addListener(ModNetworking::onServerTick);
        MinecraftForge.EVENT_BUS.addListener(ModNetworking::onPlayerLoggedIn);
        MinecraftForge.EVENT_BUS.addListener(ModNetworking::onPlayerLoggedOut);
    }

    // ===================== S 端 / C 端处理器 =====================

    /**
     * 服务端:打开虚拟工作台(v2.1 —— 不走 openMenu,直接赋值 containerMenu + 自定义包)。
     * 先静默关闭旧菜单(doCloseContainer 不发包,避免把客户端刚打开的界面关掉)。
     */
    private static void handleOpenVirtualCraft(OpenVirtualCraft payload, NetworkEvent.Context ctx) {
        ServerPlayer player = ctx.getSender();
        if (player != null) {
            RediMod.LOGGER.info("[redi] S:收到打开虚拟工作台请求,当前 containerMenu={}",
                    player.containerMenu == null ? "null" : player.containerMenu.getClass().getSimpleName());
            if (player.containerMenu != player.inventoryMenu) {
                player.doCloseContainer();
            }
            int containerId = VIRTUAL_MENU_IDS.incrementAndGet();
            VirtualCraftMenu menu = new VirtualCraftMenu(containerId, player.getInventory());
            player.containerMenu = menu;
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), OpenVirtualWorkbench.of(containerId, menu));
            menu.setSynchronizer(new VirtualMenuSynchronizer(player));
            RediMod.LOGGER.info("[redi] S:虚拟工作台已打开 containerId={}", containerId);
        }
    }

    /** 客户端:收到 OpenVirtualWorkbench → 构造同 containerId 的菜单挂到 player.containerMenu。 */
    private static void handleOpenVirtualWorkbench(OpenVirtualWorkbench payload) {
        try {
            ClientHandlers.openVirtualWorkbench(payload);
        } catch (Throwable t) {
            RediMod.LOGGER.warn("[redi] 客户端处理工作台同步失败", t);
        }
    }

    private static void handleSmeltRequest(SmeltRequest payload, NetworkEvent.Context ctx) {
        ServerPlayer player = ctx.getSender();
        if (player != null) {
            VirtualSmelter.handleRequest(player, payload.itemId(), payload.count());
        }
    }

    private static void handleSmeltCancel(NetworkEvent.Context ctx) {
        ServerPlayer player = ctx.getSender();
        if (player != null) {
            VirtualSmelter.cancel(player);
        }
    }

    private static void handleSmeltCollect(NetworkEvent.Context ctx) {
        ServerPlayer player = ctx.getSender();
        if (player != null) {
            VirtualSmelter.collect(player);
        }
    }

    private static void handleSmeltSync(SmeltStateSync payload) {
        try {
            ClientHandlers.smeltSync(payload);
        } catch (Throwable t) {
            RediMod.LOGGER.warn("[redi] 客户端处理冶炼同步失败", t);
        }
    }

    // ===================== 游戏总线事件 → 会话 =====================

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            VirtualSmelter.serverTick(event.getServer());
        }
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            VirtualSmelter.onLogin(player);
            VirtualCraftMenu.onLogin(player);
        }
    }

    private static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            VirtualSmelter.onLogout(player);
            VirtualCraftMenu.onLogout(player);
        }
    }

    // ===================== 服务端菜单同步器(镜像 ServerPlayer 私有实现) =====================

    private static final class VirtualMenuSynchronizer implements ContainerSynchronizer {
        private final ServerPlayer player;

        VirtualMenuSynchronizer(ServerPlayer player) {
            this.player = player;
        }

        @Override
        public void sendInitialData(AbstractContainerMenu menu, NonNullList<ItemStack> items,
                ItemStack carried, int[] stateData) {
            this.player.connection.send(new ClientboundContainerSetContentPacket(
                    menu.containerId, menu.incrementStateId(), items, carried));
            for (int i = 0; i < stateData.length; i++) {
                this.player.connection.send(new ClientboundContainerSetDataPacket(menu.containerId, i, stateData[i]));
            }
        }

        @Override
        public void sendSlotChange(AbstractContainerMenu menu, int slot, ItemStack stack) {
            this.player.connection.send(new ClientboundContainerSetSlotPacket(
                    menu.containerId, menu.incrementStateId(), slot, stack));
        }

        @Override
        public void sendCarriedChange(AbstractContainerMenu menu, ItemStack stack) {
            this.player.connection.send(new ClientboundContainerSetSlotPacket(
                    -1, menu.incrementStateId(), -1, stack));
        }

        @Override
        public void sendDataChange(AbstractContainerMenu menu, int id, int value) {
            this.player.connection.send(new ClientboundContainerSetDataPacket(menu.containerId, id, value));
        }
    }

    private ModNetworking() {
    }
}
