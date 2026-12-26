package dev.kizuna.meridian.currency;

import dev.kizuna.meridian.inventory.MobInventories;
import dev.kizuna.meridian.protocol.pb.BodyMessages.MeridianOpeningStage;
import dev.kizuna.meridian.protocol.pb.BodyMessages.Realm;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** 走原版自然生成的初始化，再让世界自己走刻：没修为的一文没有，有修为的照发。 */
public final class NaturalCorpsePurseGameTest {
    private static final List<EntityType<? extends Mob>> CORPSES = List.of(EntityTypes.ZOMBIE, EntityTypes.HUSK,
            EntityTypes.DROWNED, EntityTypes.ZOMBIE_VILLAGER, EntityTypes.ZOMBIFIED_PIGLIN);
    private static final List<EntityType<? extends Mob>> BONES = List.of(EntityTypes.SKELETON, EntityTypes.STRAY,
            EntityTypes.BOGGED, EntityTypes.PARCHED, EntityTypes.WITHER_SKELETON);
    private static final int MIN_MORTALS = 100;
    // 最低难度下黑僵和毛僵合计约 7%，三百只里一只都没有的几率不到十亿分之一。
    private static final int NATURALS = 300;
    private static final int ISSUE_TICKS = 3;
    private static final int GRID = 6;
    private static final Pay CORPSE_PAY = new Pay(6, 18, 8);
    private static final Pay BONES_PAY = new Pay(4, 12, 13);

    @GameTest
    public void mortalCorpsesDropNoMoneyAndRankedOnesArePaid(GameTestHelper test) {
        check(test, CORPSES, CORPSE_PAY, "mortal_corpses_drop_no_money_and_ranked_ones_are_paid");
    }

    @GameTest
    public void mortalBonesDropNoMoneyAndRankedOnesArePaid(GameTestHelper test) {
        check(test, BONES, BONES_PAY, "mortal_bones_drop_no_money_and_ranked_ones_are_paid");
    }

    private static void check(GameTestHelper test, List<EntityType<? extends Mob>> family, Pay pay, String name) {
        var mobs = new ArrayList<Mob>();
        for (int index = 0; index < NATURALS; index++) {
            mobs.add(spawn(test, family.get(index % family.size()), index));
        }
        test.runAfterDelay(ISSUE_TICKS, () -> {
            var wrong = new ArrayList<String>();
            var mortals = new ArrayList<Mob>();
            for (var mob : mobs) {
                // 先读背囊再读身体：读身体会建身，次序反了就看不出首刻漏发。
                long money = value(MobInventories.inventory(mob).snapshot());
                int rank = rank(mob);
                if (rank == 0) {
                    mortals.add(mob);
                }
                boolean right = switch (rank) {
                    case 0 -> money == 0;
                    case 1 -> money >= pay.wanderingMin() && money <= pay.wanderingMax();
                    default -> money >= pay.trueMin();
                };
                if (!right) {
                    wrong.add(mob.getType().toShortString() + " 档 " + rank + " 带 " + money + " 文");
                }
            }
            mortals.forEach(mob -> mob.die(mob.damageSources().genericKill()));
            long dropped = ground(test);
            mobs.forEach(Mob::discard);
            int cultivated = mobs.size() - mortals.size();
            test.assertTrue(mortals.size() >= MIN_MORTALS && cultivated > 0,
                    "样本不够：没修为 " + mortals.size() + " 只，有修为 " + cultivated + " 只");
            var rankedWrong = wrong.stream().filter(line -> !line.contains("档 0")).toList();
            test.assertTrue(dropped == 0 && wrong.isEmpty(), "杀了 " + mortals.size() + " 只没修为的，掉了 "
                    + dropped + " 文；有修为的 " + cultivated + " 只，钱数不对的 " + rankedWrong.size() + " 只："
                    + rankedWrong.stream().limit(8).toList());
            System.out.println("PURSE_TEST_OK " + name + " cultivated=" + cultivated);
            test.succeed();
        });
    }

    private static int rank(Mob mob) {
        // 幼体没有身体，算没修为。
        var body = VanillaDamageFabric.inspectBody(mob);
        if (body.isEmpty()) {
            return 0;
        }
        if (body.get().getRealmValue() >= Realm.TRUE_QI_VALUE) {
            return 2;
        }
        return body.get().getMeridianStatesList().stream()
                .anyMatch(state -> state.getOpening().getStage() == MeridianOpeningStage.OPENED) ? 1 : 0;
    }

    private static Mob spawn(GameTestHelper test, EntityType<? extends Mob> type, int index) {
        var level = test.getLevel();
        var mob = type.create(level, EntitySpawnReason.NATURAL);
        // 摊开站，免得挤伤；关掉 AI，几刻里不互相打、不走出场地。
        var cell = new BlockPos(1 + index % GRID, 1, 1 + index / GRID % GRID);
        var at = Vec3.atBottomCenterOf(test.absolutePos(cell));
        mob.snapTo(at.x, at.y, at.z, 0, 0);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), EntitySpawnReason.NATURAL, null);
        mob.setNoAi(true /* noAi */);
        mob.setPersistenceRequired();
        test.assertTrue(level.addFreshEntity(mob), "怪未入场");
        return mob;
    }

    private static long ground(GameTestHelper test) {
        var area = AABB.encapsulatingFullBlocks(test.absolutePos(BlockPos.ZERO),
                test.absolutePos(new BlockPos(GRID + 1, GRID + 1, GRID + 1)));
        return value(test.getLevel().getEntitiesOfClass(ItemEntity.class, area).stream()
                .map(ItemEntity::getItem).toList());
    }

    private static long value(List<ItemStack> stacks) {
        long total = 0;
        for (var coin : CurrencyMod.catalog().denominations()) {
            total += coin.value() * SettlementPlan.count(stacks, coin.item());
        }
        return total;
    }

    private record Pay(int wanderingMin, int wanderingMax, int trueMin) {
    }
}
