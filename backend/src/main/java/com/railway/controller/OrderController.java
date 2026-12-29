package com.railway.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.railway.common.Result;
import com.railway.entity.Order;
import com.railway.mapper.OrderMapper;
import com.railway.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequiredArgsConstructor
public class OrderController {

    private final OrderMapper orderMapper;
    private final OrderService orderService;

    @GetMapping("/api/order-service/order/ticket/query")
    public Result<?> queryOrder(@RequestParam String orderSn, @RequestAttribute Long userId) {
        Order order = orderService.findOrder(orderSn, userId);
        return Result.success(Map.of("order", order, "passengerDetails", orderService.items(order)));
    }

    @GetMapping({"/api/order-service/order/ticket/page", "/api/order-service/order/ticket/self/page"})
    public Result<?> pageOrders(
            @RequestParam(defaultValue = "1") Integer current,
            @RequestParam(defaultValue = "10") Integer size,
            @RequestAttribute Long userId) {
        Page<Order> page = new Page<>(current, size);
        orderMapper.selectPage(page, new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .orderByDesc(Order::getCreateTime, Order::getId));
        return Result.success(Map.of("records", page.getRecords(), "total", page.getTotal(),
                "current", page.getCurrent(), "size", page.getSize()));
    }
}
