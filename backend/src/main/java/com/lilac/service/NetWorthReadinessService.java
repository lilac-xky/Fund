package com.lilac.service;

import com.lilac.engine.model.NetWorthReadiness;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 晚间净值就绪判定，回答「现在该不该发晚间邮件」，避免在净值还没公布时就发出一堆缺口
 */
public interface NetWorthReadinessService {

    /**
     * 判定指定交易日的净值是否已到齐可以发信，只读库不请求上游，供页面轮询使用
     *
     * @param tradeDate 交易日
     * @param now       当前时刻，用于判断是否已到截止时刻
     * @return 就绪判定
     */
    NetWorthReadiness check(LocalDate tradeDate, LocalDateTime now);

    /**
     * 判定净值是否已到齐，refresh 为真时先主动刷新净值再判定
     *
     * @param tradeDate 交易日
     * @param now       当前时刻
     * @param refresh   是否先向上游刷新净值；页面轮询必须传 false
     * @return 就绪判定
     */
    NetWorthReadiness check(LocalDate tradeDate, LocalDateTime now, boolean refresh);
}
