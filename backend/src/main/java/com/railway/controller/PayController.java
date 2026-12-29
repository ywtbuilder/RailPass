package com.railway.controller;

import com.railway.common.Result;
import com.railway.entity.Pay;
import com.railway.service.OrderService;
import com.railway.service.OrderService.PayCreateRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequiredArgsConstructor
public class PayController {

    private final OrderService orderService;

    @PostMapping("/api/pay-service/pay/create")
    public Result<?> createPay(@RequestBody PayCreateRequest req, @RequestAttribute Long userId) {
        Pay pay = orderService.pay(req, userId);
        return Result.success(Map.of("paySn", pay.getPaySn(), "status", pay.getStatus()));
    }

    @GetMapping("/api/pay-service/pay/query/order-sn")
    public Result<?> queryPayByOrderSn(@RequestParam String orderSn, @RequestAttribute Long userId) {
        Pay pay = orderService.payment(orderService.findOrder(orderSn, userId));
        return Result.success(pay == null ? Map.of("status", 0) : pay);
    }
}
