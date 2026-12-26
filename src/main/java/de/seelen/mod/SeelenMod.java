java
package de.seelen.mod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

public class SeelenMod implements ModInitializer {
	/** Name, den das Netherite-Schwert am Amboss bekommen muss. */
	public static final String WEAPON_NAME = "Duskblade";

	enum Ability {
		SLASH("Schattenhieb", 4000L),
		NOVA("Blutsturm", 12000L);

		final String displayName;
		final long cooldownMs;

		Ability(String displayName, long cooldownMs) {
			this.displayName = displayName;
			this.cooldownMs = cooldownMs;
		}
	}

	/** Aufgabe, die jeden Server-Tick laeuft, bis sie true zurueckgibt. */
	interface Task {
		boolean tick();
	}

	private static final List<Task> ACTIVE = new ArrayList<>();
	private static final List<Task> NEW = new ArrayList<>();
	private static final Map<UUID, Integer> SELECTED = new HashMap<>();
	private static final Map<UUID, Long> LAST_SWITCH = new HashMap<>();
	private static final Map<String, Long> COOLDOWN = new HashMap<>();

	@Override
	public void onInitialize() {
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			ACTIVE.addAll(NEW);
			NEW.clear();
			ACTIVE.removeIf(task -> {
				try {
					return task.tick();
				} catch (Exception e) {
					e.printStackTrace();
					return true;
				}
			});
		});

		UseItemCallback.EVENT.register((player, level, hand) -> {
			if (!(player instanceof ServerPlayer sp) || hand != InteractionHand.MAIN_HAND) {
				return InteractionResult.PASS;
			}
			if (!isWeapon(sp.getItemInHand(hand))) {
				return InteractionResult.PASS;
			}
			handle(sp);
			return InteractionResult.SUCCESS;
		});
	}

	/** Ein Netherite-Schwert mit dem Namen "Duskblade" ist die Seelenwaffe. */
	private static boolean isWeapon(ItemStack stack) {
		if (!stack.is(Items.NETHERITE_SWORD)) {
			return false;
		}
		Component name = stack.get(DataComponents.CUSTOM_NAME);
		return name != null && name.getString().trim().equalsIgnoreCase(WEAPON_NAME);
	}

	private static void handle(ServerPlayer p) {
		Ability[] all = Ability.values();
		UUID id = p.getUUID();
		int sel = SELECTED.getOrDefault(id, 0) % all.length;
		long now = System.currentTimeMillis();

		// Schleichen + Rechtsklick: naechste Faehigkeit
		if (p.isShiftKeyDown()) {
			Long last = LAST_SWITCH.get(id);
			if (last == null || now - last >= 300L) {
				LAST_SWITCH.put(id, now);
				sel = (sel + 1) % all.length;
				SELECTED.put(id, sel);
				actionBar(p, "Faehigkeit: " + all[sel].displayName, ChatFormatting.DARK_PURPLE);
			}
			return;
		}

		Ability ab = all[sel];
		String key = id + ":" + ab.name();
		Long until = COOLDOWN.get(key);
		if (until != null && until > now) {
			long sec = (until - now) / 1000L + 1L;
			actionBar(p, ab.displayName + ": " + sec + "s", ChatFormatting.RED);
			return;
		}
		boolean ok = switch (ab) {
			case SLASH -> slash(p);
			case NOVA -> nova(p);
		};
		if (ok) {
			COOLDOWN.put(key, now + ab.cooldownMs);
		}
	}

	private static void actionBar(ServerPlayer p, String text, ChatFormatting color) {
		p.sendSystemMessage(Component.literal(text).withStyle(color), true);
	}

	// ------------------------------------------------------------ Faehigkeiten

	/** Schattenhieb: eine durchschlagende Schattenwelle nach vorn. */
	private static boolean slash(ServerPlayer p) {
		ServerLevel l = (ServerLevel) p.level();
		Vec3 dir = p.getLookAngle().normalize();
		Vec3 s = dir.cross(new Vec3(0, 1, 0));
		if (s.lengthSqr() < 1e-4) {
			s = new Vec3(1, 0, 0);
		}
		final Vec3 side = s.normalize();
		final Vec3[] cur = { p.getEyePosition().add(dir) };
		final Set<UUID> hit = new HashSet<>();
		final int[] age = { 0 };

		sound(l, cur[0], SoundEvents.PLAYER_ATTACK_SWEEP, 2f, 0.5f);
		sound(l, cur[0], SoundEvents.WITHER_SHOOT, 1f, 1.4f);

		NEW.add(() -> {
			for (int step = 0; step < 2; step++) {
				cur[0] = cur[0].add(dir);
				if (!passable(l, cur[0])) {
					shadow(l, cur[0], 30, 0.6);
					return true;
				}
				for (double t = -1; t <= 1.01; t += 0.2) {
					Vec3 q = cur[0].add(side.scale(t * 3)).add(0, 1.2 - t * t * 1.2, 0);
					shadow(l, q, 2, 0.05);
				}
				for (LivingEntity e : near(l, p, cur[0], 3.0)) {
					if (hit.add(e.getUUID())) {
						damage(l, p, e, 12f);
						e.push(dir.x * 1.2, 0.3, dir.z * 1.2);
						shadow(l, e.position().add(0, 1, 0), 40, 0.5);
					}
				}
			}
			return ++age[0] > 15;
		});
		return true;
	}

	/** Blutsturm: Blutwelle um dich, verletzt Gegner, laesst sie bluten und heilt dich. */
	private static boolean nova(ServerPlayer p) {
		ServerLevel l = (ServerLevel) p.level();
		final Vec3 c = p.position().add(0, 0.2, 0);
		sound(l, c, SoundEvents.WITHER_BREAK_BLOCK, 2f, 0.5f);
		sound(l, c, SoundEvents.WARDEN_SONIC_BOOM, 1f, 1.2f);

		float healed = 0f;
		for (LivingEntity e : near(l, p, c, 9.0)) {
			damage(l, p, e, 14f);
			e.addEffect(new MobEffectInstance(MobEffects.WITHER, 60, 0));
			Vec3 v = e.position().subtract(c);
			if (v.lengthSqr() < 1e-4) {
				v = new Vec3(0, 1, 0);
			}
			v = v.normalize().scale(1.2);
			e.push(v.x, 0.4, v.z);
			blood(l, e.position().add(0, 1, 0), 30, 0.5);
			healed = Math.min(10f, healed + 2f);
		}
		if (healed > 0f) {
			p.heal(healed);
		}

		final int[] age = { 0 };
		NEW.add(() -> {
			if (age[0] > 10) {
				return true;
			}
			double r = 1 + age[0] * 0.85;
			ring(c, r, 48, pos -> blood(l, pos, 2, 0.05));
			ring(c.add(0, 0.6, 0), r * 0.9, 36, pos -> shadow(l, pos, 1, 0.05));
			age[0]++;
			return false;
		});
		return true;
	}

	// ---------------------------------------------------------------- Helfer

	private static List<LivingEntity> near(ServerLevel l, ServerPlayer p, Vec3 c, double r) {
		AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
		List<LivingEntity> out = new ArrayList<>();
		for (LivingEntity e : l.getEntitiesOfClass(LivingEntity.class, box)) {
			if (e != p && e.isAlive() && e.position().distanceToSqr(c) <= r * r) {
				out.add(e);
			}
		}
		return out;
	}

	private static void damage(ServerLevel l, ServerPlayer p, LivingEntity target, float amount) {
		target.hurtServer(l, l.damageSources().playerAttack(p), amount);
	}

	private static boolean passable(ServerLevel l, Vec3 v) {
		BlockPos pos = BlockPos.containing(v);
		return l.getBlockState(pos).getCollisionShape(l, pos).isEmpty();
	}

	private static void ring(Vec3 center, double radius, int points, Consumer<Vec3> action) {
		for (int i = 0; i < points; i++) {
			double a = i * (Math.PI * 2 / points);
			action.accept(center.add(Math.cos(a) * radius, 0, Math.sin(a) * radius));
		}
	}

	/** Schatten-Partikel (dunkler Rauch). */
	private static void shadow(ServerLevel l, Vec3 pos, int count, double spread) {
		l.sendParticles(ParticleTypes.SMOKE, pos.x, pos.y, pos.z, count, spread, spread, spread, 0.01);
	}

	/** Blut-Partikel (rot). */
	private static void blood(ServerLevel l, Vec3 pos, int count, double spread) {
		l.sendParticles(ParticleTypes.CRIMSON_SPORE, pos.x, pos.y, pos.z, count, spread, spread, spread, 0.02);
		l.sendParticles(ParticleTypes.DAMAGE_INDICATOR, pos.x, pos.y, pos.z, Math.max(1, count / 6), spread, spread, spread, 0.02);
	}

	private static void sound(ServerLevel l, Vec3 pos, SoundEvent event, float volume, float pitch) {
		l.playSound((Player) null, pos.x, pos.y, pos.z, event, SoundSource.PLAYERS, volume, pitch);
	}
}
