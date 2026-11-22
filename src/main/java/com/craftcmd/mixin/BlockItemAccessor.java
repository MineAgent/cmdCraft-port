/*
 * SPDX-License-Identifier: LGPL-3.0-only
 * Copyright (C) 2026 MineAgent
 */

package com.craftcmd.mixin;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes the protected placement checks of {@link BlockItem} so {@code PlacementProbe} can report
 * why a block cannot be placed without duplicating (or approximating) vanilla's rules.
 */
@Mixin(BlockItem.class)
public interface BlockItemAccessor {
	@Invoker("getPlacementState")
	BlockState craftcmd$getPlacementState(BlockPlaceContext context);

	@Invoker("canPlace")
	boolean craftcmd$canPlace(BlockPlaceContext context, BlockState state);

	@Invoker("mustSurvive")
	boolean craftcmd$mustSurvive();
}
