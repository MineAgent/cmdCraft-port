/*
 * SPDX-License-Identifier: LGPL-3.0-only
 * Copyright (C) 2026 MineAgent
 */

package com.craftcmd;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

/**
 * A fully validated crafting job: which grid positions have to be filled with which items, how many
 * times the recipe has to be crafted and which items the player has to own for it.
 *
 * <p>Everything is derived from the client side recipe book (1.21.1 only sends
 * {@link RecipeHolder}s, not full server data). Every candidate plan is simulated against a copy of
 * the player's inventory before it is accepted, so a plan that cannot be executed never reaches
 * {@link CraftJob}.</p>
 */
public final class CraftPlan {
	/** Main inventory + hotbar; armour and offhand slots are intentionally ignored. */
	public static final int INVENTORY_SLOTS = 36;

	/** A grid position that has to be filled with one of {@code candidates}. */
	public record Position(int gridIndex, List<ItemStack> candidates) {
	}

	/** Thrown when a recipe cannot be crafted; carries the user facing message. */
	public static final class Failure extends Exception {
		public final transient Component message;

		Failure(Component message) {
			super(message.getString());
			this.message = message;
		}
	}

	private final ResourceLocation itemId;
	private final ResourceLocation recipeId;
	private final ItemStack result;
	private final int resultPerCraft;
	private final int crafts;
	private final int requestedAmount;
	private final List<Position> positions;

	private CraftPlan(ResourceLocation itemId, ResourceLocation recipeId, ItemStack result, int resultPerCraft,
			int crafts, int requestedAmount, List<Position> positions) {
		this.itemId = itemId;
		this.recipeId = recipeId;
		this.result = result;
		this.resultPerCraft = resultPerCraft;
		this.crafts = crafts;
		this.requestedAmount = requestedAmount;
		this.positions = List.copyOf(positions);
	}

	public ResourceLocation itemId() {
		return this.itemId;
	}

	public ResourceLocation recipeId() {
		return this.recipeId;
	}

	/** Prototype of the crafted stack; its count is the amount produced by a single craft. */
	public ItemStack result() {
		return this.result;
	}

	public int resultPerCraft() {
		return this.resultPerCraft;
	}

	public int crafts() {
		return this.crafts;
	}

	public int requestedAmount() {
		return this.requestedAmount;
	}

	public List<Position> positions() {
		return this.positions;
	}

	public int totalResultCount() {
		return this.crafts * this.resultPerCraft;
	}

	public int totalIngredientCount() {
		return this.crafts * this.positions.size();
	}

	public static boolean accepts(Position position, ItemStack stack) {
		if (stack.isEmpty()) {
			return false;
		}

		for (ItemStack candidate : position.candidates()) {
			if (stack.is(candidate.getItem())) {
				return true;
			}
		}

		return false;
	}

	// ------------------------------------------------------------------
	// plan building
	// ------------------------------------------------------------------

	public static CraftPlan build(Minecraft client, ResourceLocation itemId, int requestedAmount,
			RecipeBookMenu<CraftingInput, CraftingRecipe> menu) throws Failure {
		if (client.player == null || client.level == null) {
			throw new Failure(Component.translatable("craftcmd.error.not_ready"));
		}

		Item item = BuiltInRegistries.ITEM.getOptional(itemId).orElse(null);

		if (item == null) {
			throw new Failure(Component.translatable("craftcmd.error.unknown_item", itemId.toString()));
		}

		List<RecipeHolder<CraftingRecipe>> entries = collectEntries(client, item);

		if (entries.isEmpty()) {
			throw new Failure(Component.translatable("craftcmd.error.no_recipe", itemId.toString()));
		}

		List<CraftPlan> candidates = new ArrayList<>();
		Component lastFailure = null;

		for (RecipeHolder<CraftingRecipe> entry : entries) {
			try {
				candidates.add(fromEntry(client, menu, entry, requestedAmount, itemId));
			} catch (Failure failure) {
				lastFailure = failure.message;
			}
		}

		if (candidates.isEmpty()) {
			throw new Failure(lastFailure != null ? lastFailure
					: Component.translatable("craftcmd.error.unsupported", itemId.toString()));
		}

		candidates.sort(Comparator.comparingInt(CraftPlan::totalIngredientCount));
		return candidates.get(0);
	}

	/**
	 * Collects the unlocked crafting recipes that produce {@code item}. The 1.21.1 client recipe book
	 * exposes {@link RecipeHolder}s grouped in {@link RecipeCollection}s; only recipes the player has
	 * actually unlocked are considered.
	 */
	private static List<RecipeHolder<CraftingRecipe>> collectEntries(Minecraft client, Item item) {
		List<RecipeHolder<CraftingRecipe>> entries = new ArrayList<>();
		var book = client.player.getRecipeBook();

		for (RecipeCollection collection : book.getCollections()) {
			for (RecipeHolder<?> holder : collection.getRecipes()) {
				if (!book.contains(holder)) {
					continue;
				}

				if (!(holder.value() instanceof ShapedRecipe) && !(holder.value() instanceof ShapelessRecipe)) {
					continue;
				}

				CraftingRecipe recipe = (CraftingRecipe) holder.value();
				ItemStack result;

				try {
					result = recipe.getResultItem(client.level.registryAccess());
				} catch (RuntimeException exception) {
					continue;
				}

				if (result.isEmpty() || !result.is(item)) {
					continue;
				}

				entries.add(new RecipeHolder<>(holder.id(), recipe));
			}
		}

		return entries;
	}

	private static CraftPlan fromEntry(Minecraft client, RecipeBookMenu<CraftingInput, CraftingRecipe> menu,
			RecipeHolder<CraftingRecipe> entry, int requestedAmount, ResourceLocation itemId) throws Failure {
		CraftingRecipe recipe = entry.value();
		ItemStack result = recipe.getResultItem(client.level.registryAccess()).copy();

		if (result.isEmpty()) {
			throw new Failure(Component.translatable("craftcmd.error.unsupported", itemId.toString()));
		}

		int resultPerCraft = Math.max(1, result.getCount());
		result.setCount(resultPerCraft);
		int crafts = Math.max(1, (requestedAmount + resultPerCraft - 1) / resultPerCraft);

		int gridWidth = menu.getGridWidth();
		int gridHeight = menu.getGridHeight();
		List<Position> positions = new ArrayList<>();

		if (recipe instanceof ShapedRecipe shaped) {
			int width = shaped.getWidth();
			int height = shaped.getHeight();

			if (width > gridWidth || height > gridHeight) {
				throw new Failure(Component.translatable("craftcmd.error.needs_table"));
			}

			List<Ingredient> ingredients = shaped.getIngredients();

			for (int i = 0; i < width * height && i < ingredients.size(); i++) {
				Ingredient ingredient = ingredients.get(i);

				if (ingredient.isEmpty()) {
					continue;
				}

				int x = i % width;
				int y = i / width;
				positions.add(new Position(y * gridWidth + x, resolve(ingredient, itemId)));
			}
		} else if (recipe instanceof ShapelessRecipe shapeless) {
			List<Ingredient> ingredients = shapeless.getIngredients();

			if (ingredients.size() > gridWidth * gridHeight) {
				throw new Failure(Component.translatable("craftcmd.error.needs_table"));
			}

			int index = 0;

			for (Ingredient ingredient : ingredients) {
				if (ingredient.isEmpty()) {
					continue;
				}

				positions.add(new Position(index++, resolve(ingredient, itemId)));
			}
		} else {
			throw new Failure(Component.translatable("craftcmd.error.unsupported", itemId.toString()));
		}

		if (positions.isEmpty()) {
			throw new Failure(Component.translatable("craftcmd.error.unsupported", itemId.toString()));
		}

		Inventory inventory = client.player.getInventory();
		List<ItemStack> pool = new ArrayList<>(INVENTORY_SLOTS);

		for (int i = 0; i < INVENTORY_SLOTS; i++) {
			pool.add(inventory.getItem(i).copy());
		}

		consume(pool, positions, crafts);
		int remaining = insert(pool, result, crafts * resultPerCraft);

		if (remaining > 0) {
			throw new Failure(Component.translatable("craftcmd.error.no_space", result.getHoverName(),
					crafts * resultPerCraft));
		}

		return new CraftPlan(itemId, entry.id(), result, resultPerCraft, crafts, requestedAmount, positions);
	}

	private static List<ItemStack> resolve(Ingredient ingredient, ResourceLocation itemId) throws Failure {
		ItemStack[] stacks = ingredient.getItems();
		List<ItemStack> usable = new ArrayList<>(stacks.length);

		for (ItemStack stack : stacks) {
			if (!stack.isEmpty()) {
				usable.add(stack);
			}
		}

		if (usable.isEmpty()) {
			throw new Failure(Component.translatable("craftcmd.error.unsupported", itemId.toString()));
		}

		return usable;
	}

	/**
	 * Consumes the ingredients for {@code crafts} crafts from the given inventory copy. Items that are
	 * accepted by fewer grid positions are preferred, so that flexible ingredients (tags) are kept for
	 * the positions that can only use them.
	 */
	private static void consume(List<ItemStack> pool, List<Position> positions, int crafts) throws Failure {
		List<ItemStack> initial = new ArrayList<>(pool.size());

		for (ItemStack stack : pool) {
			initial.add(stack.copy());
		}

		for (int craft = 0; craft < crafts; craft++) {
			for (int p = 0; p < positions.size(); p++) {
				Position position = positions.get(p);
				int bestSlot = -1;
				int bestFlexibility = Integer.MAX_VALUE;

				for (int slot = 0; slot < pool.size(); slot++) {
					ItemStack stack = pool.get(slot);

					if (stack.isEmpty() || !accepts(position, stack)) {
						continue;
					}

					int flexibility = 0;

					for (Position other : positions) {
						if (accepts(other, stack)) {
							flexibility++;
						}
					}

					if (flexibility < bestFlexibility) {
						bestFlexibility = flexibility;
						bestSlot = slot;
					}
				}

				if (bestSlot < 0) {
					// Report how much of that item the whole recipe needs, not just this one slot.
					ItemStack missing = position.candidates().get(0);
					Item item = missing.getItem();
					int groupSize = 0;

					for (Position other : positions) {
						if (acceptsItem(other, item)) {
							groupSize++;
						}
					}

					int available = 0;

					for (ItemStack stack : initial) {
						if (stack.is(item)) {
							available += stack.getCount();
						}
					}

					throw new Failure(Component.translatable("craftcmd.error.not_enough", missing.getHoverName(),
							crafts * groupSize, available));
				}

				pool.get(bestSlot).shrink(1);
			}
		}
	}

	public static boolean acceptsItem(Position position, Item item) {
		for (ItemStack candidate : position.candidates()) {
			if (candidate.is(item)) {
				return true;
			}
		}

		return false;
	}

	/** Inserts {@code amount} items into the inventory copy; returns the amount that did not fit. */
	private static int insert(List<ItemStack> pool, ItemStack prototype, int amount) {
		int remaining = amount;

		for (int i = 0; i < pool.size() && remaining > 0; i++) {
			ItemStack stack = pool.get(i);

			if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, prototype)) {
				continue;
			}

			int moved = Math.min(stack.getMaxStackSize() - stack.getCount(), remaining);

			if (moved > 0) {
				stack.grow(moved);
				remaining -= moved;
			}
		}

		for (int i = 0; i < pool.size() && remaining > 0; i++) {
			if (!pool.get(i).isEmpty()) {
				continue;
			}

			int moved = Math.min(prototype.getMaxStackSize(), remaining);
			pool.set(i, prototype.copyWithCount(moved));
			remaining -= moved;
		}

		return remaining;
	}
}
