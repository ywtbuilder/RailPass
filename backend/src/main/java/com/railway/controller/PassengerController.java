package com.railway.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.railway.common.BizException;
import com.railway.common.Result;
import com.railway.entity.Passenger;
import com.railway.mapper.PassengerMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

@RestController
@RequiredArgsConstructor
public class PassengerController {

    private final PassengerMapper passengerMapper;

    @GetMapping("/api/user-service/passenger/query")
    public Result<?> queryPassengers(@RequestAttribute String username) {
        return Result.success(passengerMapper.selectList(
                new LambdaQueryWrapper<Passenger>().eq(Passenger::getUsername, username)));
    }

    @PostMapping("/api/user-service/passenger/save")
    public Result<?> savePassenger(@RequestBody Passenger input, @RequestAttribute String username) {
        Passenger passenger = new Passenger();
        copyDetails(input, passenger);
        passenger.setUsername(username);
        passenger.setCreateDate(LocalDateTime.now());
        passenger.setVerifyStatus(1);
        passengerMapper.insert(passenger);
        return Result.success(null);
    }

    @PostMapping("/api/user-service/passenger/update")
    public Result<?> updatePassenger(@RequestBody Passenger input, @RequestAttribute String username) {
        Passenger changes = new Passenger();
        copyDetails(input, changes);
        if (passengerMapper.update(changes, ownedPassenger(username, input.getId())) != 1) {
            throw new BizException("乘车人不存在");
        }
        return Result.success(null);
    }

    @PostMapping("/api/user-service/passenger/remove")
    public Result<?> removePassenger(@RequestBody Passenger passenger, @RequestAttribute String username) {
        if (passengerMapper.delete(ownedPassenger(username, passenger.getId())) != 1) {
            throw new BizException("乘车人不存在");
        }
        return Result.success(null);
    }

    private LambdaQueryWrapper<Passenger> ownedPassenger(String username, Long id) {
        return new LambdaQueryWrapper<Passenger>().eq(Passenger::getUsername, username).eq(Passenger::getId, id);
    }

    private void copyDetails(Passenger input, Passenger target) {
        if (input.getRealName() == null || input.getRealName().isBlank()
                || input.getIdCard() == null || input.getIdCard().isBlank() || input.getIdType() == null) {
            throw new BizException("请填写姓名、证件类型和证件号码");
        }
        target.setRealName(input.getRealName().trim());
        target.setIdType(input.getIdType());
        target.setIdCard(input.getIdCard().trim());
        target.setPhone(input.getPhone());
        target.setDiscountType(input.getDiscountType());
    }
}
