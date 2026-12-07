package net.javaguides.product_service.service;


import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import net.javaguides.common_lib.dto.order.OrderItemDTO;
import net.javaguides.product_service.dto.cart.AddCartRequestDto;
import net.javaguides.product_service.dto.cart.CartItemDto;
import net.javaguides.product_service.dto.cart.CartResponseDto;
import net.javaguides.product_service.entity.Product;
import net.javaguides.product_service.entity.ProductVariant;
import net.javaguides.product_service.exception.CartException;
import net.javaguides.product_service.projection.CartItemView;
import net.javaguides.product_service.repository.ProductVariantRepository;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.serializer.GenericToStringSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CartService {

    private final ProductService productService;
    private final ProductVariantRepository productVariantRepository;
    private final RedisTemplate<String, Object> redisTemplate;

    // max number of different items (fields) in one cart
    private static final int MAX_CART_ITEMS = 200;
    private static final long RESULT_NOT_ENOUGH_STOCK = -1L;
    private static final long RESULT_CART_FULL = -2L;

    /**
     * KEYS[1] = cart:userId
     * ARGV[1] = field (productId:variantId), ARGV[2] = quantityFromRequest, ARGV[3] = quantityFromDB (stock), ARGV[4] = max items
     * return new quantity in cart, -1 if not enough stock, -2 if cart is full
     */
    private static final DefaultRedisScript<Long> ADD_TO_CART_SCRIPT = new DefaultRedisScript<>("""
            local quantityInCart = tonumber(redis.call('HGET', KEYS[1], ARGV[1]) or '0')
            local quantityFromRequest = tonumber(ARGV[2])
            local quantityFromDB = tonumber(ARGV[3])
            local maxItems = tonumber(ARGV[4])

            if quantityInCart == 0 and redis.call('HLEN', KEYS[1]) >= maxItems then
                return -2
            end
            if quantityInCart + quantityFromRequest > quantityFromDB then
                return -1
            end
            return redis.call('HINCRBY', KEYS[1], ARGV[1], quantityFromRequest)
            """, Long.class);

    private static final long RESULT_ITEM_NOT_IN_CART = -3L;

    /**
     * KEYS[1] = cart:userId
     * ARGV[1] = field (productId:variantId), ARGV[2] = new quantity, ARGV[3] = stock
     * return new quantity (0 if removed), -3 if item is not in cart
     */
    private static final DefaultRedisScript<Long> UPDATE_QUANTITY_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 0 then
                return -3
            end
            local newQty = tonumber(ARGV[2])
            local stock = tonumber(ARGV[3])

            if newQty <= 0 or stock <= 0 then
                redis.call('HDEL', KEYS[1], ARGV[1])
                return 0
            end
            if newQty > stock then
                newQty = stock
            end
            redis.call('HSET', KEYS[1], ARGV[1], newQty)
            return newQty
            """, Long.class);

    private String buildKey(Long userId) {
        return "cart:" + userId;
    }

    /**
     * add to cart
     * key: cart:userId
     * field: productId:variantId
     * value: quantity
     * @param request
     */
    public void addToCart(AddCartRequestDto request) {
        // quantity the user wants to add (from client)
        Integer quantityFromRequest = request.getQuantity();
        if (quantityFromRequest == null || quantityFromRequest <= 0) {
            throw new CartException("Quantity must be greater than 0", HttpStatus.BAD_REQUEST);
        }

        // stock quantity of the variant (from DB, never trust client)
        Long variantId = parseVariantId(request.getVariantId());
        int quantityFromDB = productVariantRepository.findById(variantId)
                .map(ProductVariant::getStockQuantity)
                .map(s -> Math.max(s, 0))
                .orElseThrow(() -> new CartException("Product variant not found", HttpStatus.NOT_FOUND));

        String key = buildKey(request.getUserId());
        String field = request.getProductId()
                + ":" + request.getVariantId();

        // check stock + cart size and increment in one atomic script (safe against concurrent adds)
        Long result = redisTemplate.execute(
                ADD_TO_CART_SCRIPT,
                StringRedisSerializer.UTF_8,
                new GenericToStringSerializer<>(Long.class),
                List.of(key),
                field, String.valueOf(quantityFromRequest), String.valueOf(quantityFromDB), String.valueOf(MAX_CART_ITEMS));

        if (result == null) {
            throw new CartException("Unable to add item to cart", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        if (result == RESULT_NOT_ENOUGH_STOCK) {
            throw new CartException("Not enough stock, only " + quantityFromDB + " item(s) available", HttpStatus.BAD_REQUEST);
        }
        if (result == RESULT_CART_FULL) {
            throw new CartException("Cart is full, maximum " + MAX_CART_ITEMS + " different items", HttpStatus.BAD_REQUEST);
        }
    }

    private Long parseVariantId(String variantId) {
        try {
            return Long.valueOf(variantId);
        } catch (NumberFormatException e) {
            throw new CartException("Invalid variantId", HttpStatus.BAD_REQUEST);
        }
    }

    /**
     * remove cart item selected
     * @param request
     */
    public void removeCartItemSelected(AddCartRequestDto request) {
        String key = buildKey(request.getUserId());
        String field = request.getProductId()
                + ":" + request.getVariantId();

        // remove item from redis hash
        redisTemplate.opsForHash()
                .delete(key, field);
    }

    // add stock to redis cache
//    private void addStockToCache(String productId, String variantId) {
//        String stockey = "stock:" + productId + ":" + variantId;
//        if (redisTemplate.hasKey(stockey)) {
//            return;
//        }
//        Optional<Integer> variant = productVariantRepository.findById(Long.valueOf(variantId)).map(ProductVariant::getStockQuantity);
//        if (variant.isEmpty()) {
//            return;
//        }
//        redisTemplate.opsForValue().set(stockey, variant.orElse(0));
//
//    }

    /**
     * get cart by userId
     * @param userId
     * @return
     */
    public CartResponseDto getCart(Long userId) {
        // get key : cart:UserId
        String key = buildKey(userId);



        // get all entries in hash redis by key
        Map<Object, Object> entries = redisTemplate.opsForHash().entries(buildKey(userId));
        if (entries.isEmpty()) {
            return new CartResponseDto(userId.toString(), List.of());
        }

        // cau truc cua redis: key = cart:userId, field = productId:variantId, value = quantity
        // parse redis data
        List<CartItemDto> items = entries.entrySet().stream()
                .map(e -> {
                    // split productId, variantId, color from the key
                    String[] parts = e.getKey().toString().split(":");
                    String productId = parts[0];
                    Long variantId = Long.parseLong(parts[1]);
                    Integer quantity = Integer.parseInt(e.getValue().toString());

                    CartItemDto dto = new CartItemDto();
                    dto.setId(productId);
                    dto.setVariantId(variantId);
                    dto.setQuantity(quantity);
                    return dto;
                })
                .toList();

        // get list variant id
        List<Long> variantIdList = items.stream()
                .map(CartItemDto::getVariantId)
                .distinct()
                .toList();

        // get list cart item view from db
        List<CartItemView> cartItemViewList = productVariantRepository.getCartItems(variantIdList);

        Map<Long, CartItemView> cartItemMap = cartItemViewList.stream()
                .collect(Collectors.toMap(CartItemView::getVariantId, p -> p));

        // merge data
        items.forEach(item -> {
            CartItemView v  = cartItemMap.get(item.getVariantId());
            if (v != null) {
                item.setName(v.getProductName());
                item.setImageUrl(v.getImageUrl());
                item.setPrice(v.getPrice());
                item.setColor(v.getColor());
            }
        });

        return new CartResponseDto(userId.toString(), items);
    }


    /**
     * Set the quantity of an item already in the cart (absolute value, not increment).
     * Quantity <= 0 or out of stock removes the item; quantity above stock is capped to stock.
     * @return new quantity in cart (0 if removed)
     */
    public int updateQuantity(AddCartRequestDto request) {
        Integer quantityFromRequest = request.getQuantity();
        if (quantityFromRequest == null) {
            throw new CartException("Quantity is required", HttpStatus.BAD_REQUEST);
        }

        // stock quantity of the variant (from DB, never trust client)
        Long variantId = parseVariantId(request.getVariantId());
        int quantityFromDB = productVariantRepository.findById(variantId)
                .map(ProductVariant::getStockQuantity)
                .map(s -> Math.max(s, 0))
                .orElseThrow(() -> new CartException("Product variant not found", HttpStatus.NOT_FOUND));

        String key = buildKey(request.getUserId());
        String field = request.getProductId() + ":" + request.getVariantId();

        Long result = redisTemplate.execute(
                UPDATE_QUANTITY_SCRIPT,
                StringRedisSerializer.UTF_8,
                new GenericToStringSerializer<>(Long.class),
                List.of(key),
                field, String.valueOf(quantityFromRequest), String.valueOf(quantityFromDB));

        if (result == null) {
            throw new CartException("Unable to update cart item", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        if (result == RESULT_ITEM_NOT_IN_CART) {
            throw new CartException("Item not found in cart", HttpStatus.NOT_FOUND);
        }
        return result.intValue();
    }

    /**
     * Remove the ordered items (field productId:variantId) from the user's cart.
     * Idempotent: removing an item that is no longer in the cart does nothing.
     * @param userId owner of the cart
     * @param orderItems items of the reserved order
     */
    public void removeOrderedItems(Long userId, List<OrderItemDTO> orderItems) {
        if (userId == null || orderItems == null || orderItems.isEmpty()) {
            return;
        }
        Object[] fields = orderItems.stream()
                .map(item -> item.getProductId() + ":" + item.getVariantId())
                .distinct()
                .toArray();
        redisTemplate.opsForHash().delete(buildKey(userId), fields);
    }

    /**
     * delete cart by userId
     * @param userId
     */
    public void deleteCart(Long userId) {
        redisTemplate.delete(buildKey(userId));
    }
}
