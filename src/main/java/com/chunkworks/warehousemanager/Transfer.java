/* Copyright (C) 2026 Rusty Shackleford and nfx. SPDX-License-Identifier: AGPL-3.0-or-later */
package com.chunkworks.warehousemanager;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/** Moves stacks into containers the way a hopper would: top up matching stacks, then fill empty
 * slots, honouring each slot's acceptance and stack limits. */
final class Transfer {
    private Transfer() {}
    /** How deep a bundle or a box inside another is looked into for a kept-out item. */
    private static final int NESTING = 4;
    /** effects: whether a warehouse refuses the stack (D-0017): it is in {@code warehousemanager:kept_out},
     * or a bundle or a box holds one, {@link #NESTING} deep. */
    static boolean keptOut(ItemStack stack) { return keptOut(stack, 0); }
    private static boolean keptOut(ItemStack stack, int depth) {
        if (stack.isEmpty()) return false;
        if (stack.is(WarehouseManager.KEPT_OUT)) return true;
        if (depth >= NESTING) return false;
        var box = stack.get(DataComponents.CONTAINER);
        if (box != null) for (var s : box.nonEmptyItems()) if (keptOut(s, depth + 1)) return true;
        var bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) for (var s : bundle.items()) if (keptOut(s, depth + 1)) return true;
        return false;
    }
    /** effects: inserts as much of {@code stack} as fits into {@code target}, mutating the stack's
     * count; returns how many items moved. */
    static int insert(ItemStack stack, Container target) {
        int moved = 0, size = target.getContainerSize();
        for (int pass = 0; pass < 2 && !stack.isEmpty(); pass++) {
            for (int i = 0; i < size && !stack.isEmpty(); i++) {
                var slot = target.getItem(i);
                if (pass == 0 ? slot.isEmpty() || !ItemStack.isSameItemSameComponents(slot, stack) : !slot.isEmpty()) continue;
                if (!target.canPlaceItem(i, stack)) continue;
                int limit = Math.min(target.getMaxStackSize(stack), stack.getMaxStackSize());
                int room = limit - slot.getCount();
                if (room <= 0) continue;
                int n = Math.min(room, stack.getCount());
                if (slot.isEmpty()) target.setItem(i, stack.copyWithCount(n)); else slot.grow(n);
                stack.shrink(n);
                moved += n;
            }
        }
        if (moved > 0) target.setChanged();
        return moved;
    }
}
