package dev.kizuna.meridian.currency;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;

/**
 * 摊位记录本次到访，演员背囊负责收付。宿主授权可绑定到访、事件及章节，即时复查。
 * 货单要么写在数据包里（{@code catalog}），要么由宿主当场开（{@link #live}：货天天换、价钱因人而异的掌柜）。
 */
public record Stall(UUID id, Identifier catalog, Mob actor, BiPredicate<ServerPlayer, Mob> admits,
                    Optional<Live> live, Counter counter) {
    private static final Identifier LIVE = Identifier.parse("meridian_currency:live");

    /**
     * 当场开的货单。
     *
     * @param reach    客人离演员多远以内还能接着买卖（格）
     * @param wares    此刻给这位客人看的货单，买卖两页混写；每次看货、报价、成交前都会重问一遍，变了就让客人重新报价
     */
    public record Live(double reach, Function<ServerPlayer, List<MerchantOffers.Line>> wares) {
        public Live {
            Objects.requireNonNull(wares);
            if (reach <= 0) {
                throw new IllegalArgumentException("现开货单的距离不是正数");
            }
        }
    }

    /**
     * 柜面上除了货以外的布置，两种货单都能配。
     *
     * @param services 界面上方另摆的按钮：钱货两页办不了的事，点了关窗、转给宿主
     * @param noChange 找不开零钱时他自己的说法；空着用通用的提示
     * @param remark   客人点到一样能买的货，他说句什么（写在招呼那一行的位置）；给空的就留着招呼。
     *                 加减份数会重问，同一样货要给同一句
     * @param haggle   能不能讲价；空着就没有「讲价」按钮
     * @param buying   收客人东西时的说法；空着就只用通用的提示
     */
    public record Counter(List<Service> services, Optional<Component> noChange,
                          Function<ItemStack, Optional<Component>> remark, Optional<Haggle> haggle,
                          Optional<Buying> buying) {
        public static final Counter PLAIN = new Counter(List.of(), Optional.empty());

        public Counter(List<Service> services, Optional<Component> noChange) {
            this(services, noChange, goods -> Optional.empty());
        }

        public Counter(List<Service> services, Optional<Component> noChange,
                       Function<ItemStack, Optional<Component>> remark) {
            this(services, noChange, remark, Optional.empty());
        }

        public Counter(List<Service> services, Optional<Component> noChange,
                       Function<ItemStack, Optional<Component>> remark, Optional<Haggle> haggle) {
            this(services, noChange, remark, haggle, Optional.empty());
        }

        public Counter {
            services = List.copyOf(services);
            Objects.requireNonNull(noChange);
            Objects.requireNonNull(remark);
            Objects.requireNonNull(haggle);
            Objects.requireNonNull(buying);
            var ids = new HashSet<Identifier>();
            if (!services.stream().allMatch(service -> ids.add(service.id()))) {
                throw new IllegalArgumentException("界面上方的按钮重号");
            }
        }

        /** 同一套布置，收东西时按这个说。 */
        public Counter buying(Buying rule) {
            return new Counter(services, noChange, remark, haggle, Optional.of(rule));
        }
    }

    /** 买货那页一样货的讲价。结果由宿主记着、写进现开货单的价钱和份数里，这里只传话。 */
    public interface Haggle {
        /** 这样货眼下还能不能讲；不能就不摆按钮。 */
        boolean open(ItemStack goods);

        /** 客人讲了一次；返回掌柜怎么答，写在招呼那一行的位置。 */
        Component ask(ItemStack goods);
    }

    /** 卖货那页，掌柜对客人要卖的东西怎么说（两句都给空的就只用通用的提示），以及收下以后做什么。 */
    public interface Buying {
        /** 报得出价时，写在右栏钱数底下的一句短话（为什么是这个价）。 */
        Optional<Component> note(ItemStack goods);

        /** 钱匣里的钱不够付时的说法。 */
        Optional<Component> noFunds(ItemStack goods);

        /** 这样东西摆在卖货那页却不收（宿主要把这一行写成零份）：为什么不收。单价那栏改写「不收」；给空的就照常。 */
        default Optional<Component> declines(ItemStack goods) {
            return Optional.empty();
        }

        /** 钱货两清以后告诉宿主收了什么；{@code goods} 是这一笔的全部件数，一笔只告诉一次。 */
        default void bought(ItemStack goods) { }
    }

    /** 窗里的一个按钮；{@code action} 在服务端主线程跑，那时窗口已经关了。 */
    public record Service(Identifier id, Component label, Consumer<ServerPlayer> action) {
        public Service {
            Objects.requireNonNull(id);
            Objects.requireNonNull(label);
            Objects.requireNonNull(action);
        }
    }

    public Stall {
        Objects.requireNonNull(id);
        Objects.requireNonNull(catalog);
        Objects.requireNonNull(actor);
        Objects.requireNonNull(admits);
        Objects.requireNonNull(live);
        Objects.requireNonNull(counter);
    }

    public Stall(UUID id, Identifier catalog, Mob actor, BiPredicate<ServerPlayer, Mob> admits) {
        this(id, catalog, actor, admits, Optional.empty(), Counter.PLAIN);
    }

    /** 同一个摊位，换上这样的柜面布置。 */
    public Stall with(Counter dressed) {
        return new Stall(id, catalog, actor, admits, live, dressed);
    }

    public static Stall live(UUID id, Mob actor, Live live, BiPredicate<ServerPlayer, Mob> admits) {
        return new Stall(id, LIVE, actor, admits, Optional.of(live), Counter.PLAIN);
    }

    boolean accessible(ServerPlayer player) {
        return player.isAlive() && !player.isRemoved() && !player.isSpectator()
                && actor.isAlive() && !actor.isRemoved() && actor.level() == player.level()
                && near(player) && admits.test(player, actor);
    }

    private boolean near(ServerPlayer player) {
        return live.map(open -> actor.position().closerThan(player.position(), open.reach()))
                .orElseGet(() -> player.isWithinEntityInteractionRange(actor, 0));
    }
}
