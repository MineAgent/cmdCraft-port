/*
 * SPDX-License-Identifier: LGPL-3.0-only
 * Copyright (C) 2026 MineAgent
 */

package com.craftcmd;

import com.craftcmd.mixin.BlockItemAccessor;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Client-side preflight for {@code place}: reproduces the checks vanilla's {@code BlockItem.place}
 * performs before it sends the use-on packet, so a rejected placement can name the real reason
 * instead of a generic "cannot place".
 *
 * <p>This intentionally stops at the point where vanilla stops exposing information. The reason a
 * block's {@code getStateForPlacement} returned null is not available (space and orientation are
 * folded into one message), but the occupied target, missing support, disabled block, cooldown,
 * world border, build height and blocking entity (including the player, because
 * {@code LivingEntity} sets {@code blocksBuilding}) are all reported exactly.</p>
 */
final class PlacementProbe {
	private PlacementProbe() {
	}

	/** Result of the preflight: either a target position or a ready-to-send error message. */
	record Result(BlockPos target, Component error) {
		static Result ok(BlockPos target) {
			return new Result(target, null);
		}

		static Result fail(Component error) {
			return new Result(null, error);
		}

		boolean failed() {
			return this.error != null;
		}
	}

	/**
	 * Runs the same checks {@code BlockItem.place} runs, in the same order, before any packet is sent.
	 *
	 * @return the validated placement position, or the first reason the placement cannot happen
	 */
	static Result check(LocalPlayer player, ClientLevel level, ItemStack held, BlockItem blockItem,
			BlockHitResult hit) {
		BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, hit);

		if (!blockItem.getBlock().isEnabled(level.enabledFeatures())) {
			return Result.fail(Component.translatable("craftcmd.place.error.disabled",
					blockItem.getBlock().getName()));
		}

		if (!context.canPlace()) {
			BlockPos occupiedPos = context.getClickedPos();
			BlockState occupied = level.getBlockState(occupiedPos);

			return Result.fail(Component.translatable("craftcmd.place.error.occupied",
					occupiedPos.getX(), occupiedPos.getY(), occupiedPos.getZ(), occupied.getBlock().getName()));
		}

		BlockPlaceContext updated = blockItem.updatePlacementContext(context);

		if (updated == null) {
			BlockPos target = context.getClickedPos();

			return Result.fail(Component.translatable("craftcmd.place.error.no_space",
					target.getX(), target.getY(), target.getZ(), blockItem.getBlock().getName()));
		}

		BlockPos target = updated.getClickedPos();

		if (level.isOutsideBuildHeight(target)) {
			return Result.fail(Component.translatable("craftcmd.place.error.outside_height",
					target.getX(), target.getY(), target.getZ()));
		}

		if (!level.getWorldBorder().isWithinBounds(target)) {
			return Result.fail(Component.translatable("craftcmd.place.error.world_border",
					target.getX(), target.getY(), target.getZ()));
		}

		if (player.getCooldowns().isOnCooldown(held.getItem())) {
			return Result.fail(Component.translatable("craftcmd.place.error.cooldown",
					blockItem.getBlock().getName()));
		}

		BlockState requested = blockItem.getBlock().getStateForPlacement(updated);

		if (requested == null) {
			return Result.fail(Component.translatable("craftcmd.place.error.no_space",
					target.getX(), target.getY(), target.getZ(), blockItem.getBlock().getName()));
		}

		BlockItemAccessor accessor = (BlockItemAccessor) (Object) blockItem;
		BlockState placementState = accessor.craftcmd$getPlacementState(updated);

		if (placementState == null) {
			if (!accessor.craftcmd$canPlace(updated, requested)) {
				if (accessor.craftcmd$mustSurvive() && !requested.canSurvive(level, target)) {
					return Result.fail(Component.translatable("craftcmd.place.error.no_support",
							blockItem.getBlock().getName(),
							target.getX(), target.getY(), target.getZ()));
				}

				Component blockers = blockers(level, requested, target, player);

				if (blockers != null) {
					return Result.fail(blockers);
				}
			}

			return Result.fail(Component.translatable("craftcmd.place.error.failed",
					blockItem.getBlock().getName()));
		}

		return Result.ok(target);
	}

	/** Finds the entities whose collision boxes overlap the placement state, if any. */
	private static Component blockers(ClientLevel level, BlockState state, BlockPos pos, LocalPlayer player) {
		VoxelShape shape = state.getCollisionShape(level, pos, CollisionContext.of(player));

		if (shape.isEmpty()) {
			return null;
		}

		VoxelShape moved = shape.move(pos.getX(), pos.getY(), pos.getZ());
		List<String> names = new ArrayList<>();

		for (Entity entity : level.getEntities((Entity) null, moved.bounds())) {
			if (entity.isRemoved() || !entity.blocksBuilding) {
				continue;
			}

			if (!Shapes.joinIsNotEmpty(moved, Shapes.create(entity.getBoundingBox()), BooleanOp.AND)) {
				continue;
			}

			String name = entity == player
					? Component.translatable("craftcmd.place.blocker.player", entity.getName()).getString()
					: entity.getName().getString();

			if (!names.contains(name)) {
				names.add(name);
			}
		}

		if (names.isEmpty()) {
			return null;
		}

		String joined = names.size() <= 3
				? String.join(", ", names)
				: String.join(", ", names.subList(0, 3)) + " (+" + (names.size() - 3) + ")";

		return Component.translatable("craftcmd.place.error.blocked_by_entity",
				pos.getX(), pos.getY(), pos.getZ(), joined);
	}
}
