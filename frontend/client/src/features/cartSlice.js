import { createSlice } from "@reduxjs/toolkit";

const initialState = {
    items: [],
};

const cartSlice = createSlice({
    name: "cart",
    initialState,
    reducers: {
        /**
         * state: current cart state
         * action.payload: the value passed to the action creator, e.g. addToCart(payload)
         * @param {*} state 
         * @param {*} action 
         */
        addToCart(state, action) {
            const existing = state.items.find(
                (i) => i.variantId === action.payload.variantId
            );
            if (existing) {
                existing.quantity += action.payload.quantity || 1;
            } else {
                state.items.push(action.payload);
            }
        },
        addListToCart(state, action) {
            action.payload.forEach(item => {
                const existing = state.items.find(i => i.variantId === item.variantId);

                if (existing) {
                    existing.quantity += item.quantity || 1;
                } else {
                    state.items.push(item);
                }
            });
        },
        updateQuantity(state, action) {
            const { variantId, quantity } = action.payload;
            const item = state.items.find((i) => i.variantId === variantId);
            if (item && quantity >= 1) {
                item.quantity = quantity;
            }
        },
        removeItem(state, action) {
            state.items = state.items.filter(
                (i) => i.variantId !== action.payload.variantId
            );
        },
        clearCart(state) {
            state.items = [];
        }
    },
});

export const {
    addToCart,
    addListToCart,
    updateQuantity,
    removeItem,
    clearCart
} = cartSlice.actions;

export default cartSlice.reducer;

export const selectSubtotal = (state) =>
    state.cart.items.reduce(
        (sum, item) => sum + item.price * item.quantity,
        0
    );