
import QuantitySelector from "./QuantitySelector";
import { updateCartService } from "../services/CartService";
import { updateQuantity } from "../features/cartSlice";

import React, { useState } from "react";
import { useDispatch } from 'react-redux';

export default function CartQuantitySelector({
    productId,
    variantId,
    userId,
    quantity,
    stock,
    onQuantityChange
}) {

    const [newQuantity, setNewQuantity] = useState(quantity);
    const dispatch = useDispatch();

    function handleChange(value) {

        const cartInfo = {
            variantId: variantId,
            quantity: value, // quantity after clicking + or -
            productId: productId,
            userId: userId,
        }
        // send api to update quantity to cache redis
        updateCartService(cartInfo).then((res) => {

            console.log("ket qua update quantity: " + res.data);
            setNewQuantity(res.data);
            // update Redux so the Navbar badge follows, and tell the page to recompute prices
            dispatch(updateQuantity({ variantId, quantity: res.data }));
            onQuantityChange?.(variantId, res.data);

        }).catch((err) => {
            console.log("error update quantity: ", err);
        })

    }

    return (
        <QuantitySelector
            value={newQuantity}
            onChange={handleChange}
            max={stock}
        />
    );
}