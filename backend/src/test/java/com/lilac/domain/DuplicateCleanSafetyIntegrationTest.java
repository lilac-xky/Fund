package com.lilac.domain;

import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.dto.maintenance.DuplicateCleanConfirmRequest;
import com.lilac.domain.vo.DuplicateCleanReviewVO;
import com.lilac.domain.vo.DuplicateCleanResultVO;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.VarietyType;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.DuplicateCleanService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 重复清理安全回归：不同交易号的两笔同额买入不得被当成重复删除
 */
@SpringBootTest
@Transactional
class DuplicateCleanSafetyIntegrationTest {

    private static final String KEY = "OF:998801";

    @Autowired
    private DuplicateCleanService duplicateCleanService;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 准备两只相同份额成本与日期、但交易号不同的真实买入
     */
    @BeforeEach
    void setUp() {
        holdingChangeMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        holdingMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        varietyMapper.deleteByQuery(QueryWrapper.create().eq(Variety::getVarietyKey, KEY));
        Variety variety = new Variety();
        variety.setVarietyKey(KEY);
        variety.setVarietyCode("998801");
        variety.setVarietyName("重复清理安全测试基金");
        variety.setVarietyType(VarietyType.OF);
        variety.setCategory(com.lilac.enums.FundCategory.STOCK);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 无确认范围时拒绝写入，且两批及两条流水保持原样
     */
    @Test
    @DisplayName("不同交易号的同额买入不被无确认清理删除")
    void differentTradeNoAreNotDeletedWithoutConfirmation() {
        seedBuy("TRADE-ORDER-A", LocalDate.of(2026, 11, 3));
        seedBuy("TRADE-ORDER-B", LocalDate.of(2026, 11, 3));
        long holdingsBefore = holdingMapper.selectCountByQuery(QueryWrapper.create());
        long changesBefore = holdingChangeMapper.selectCountByQuery(QueryWrapper.create());
        assertThat(duplicateCleanService.preview()).isEmpty();

        assertThatThrownBy(() -> duplicateCleanService.clean())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("确认范围");

        assertThat(holdingMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(holdingsBefore);
        assertThat(holdingChangeMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(changesBefore);
    }

    /**
     * 同交易号的真实重复仅在确认预览明确选择后删除一条并保留另一条
     */
    @Test
    @DisplayName("明确确认仅清理选中真实重复批次")
    void confirmedRealDuplicateRemovesOnlySelected() {
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        DuplicateCleanReviewVO review = duplicateCleanService.review();
        assertThat(review.getGroups()).hasSize(1);
        assertThat(review.getGroups().get(0).getReviewOnly()).isFalse();
        Long removeId = Long.valueOf(review.getGroups().get(0).getRemoveIds());
        DuplicateCleanConfirmRequest request = new DuplicateCleanConfirmRequest();
        request.setPreviewToken(review.getPreviewToken());
        request.setRemoveHoldingIds(List.of(removeId));

        DuplicateCleanResultVO result = duplicateCleanService.confirm(request);

        assertThat(result.getRemovedHoldingIds()).containsExactly(removeId);
        assertThat(result.getRemovedChangeIds()).hasSize(1);
        assertThat(holdingMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(1);
        assertThat(holdingChangeMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(1);
        assertThatThrownBy(() -> duplicateCleanService.confirm(request))
                .isInstanceOf(BusinessException.class).hasMessageContaining("已过期或已执行");
    }

    /**
     * 同组有三个批次时仅移除明确确认的一个批次及其流水
     */
    @Test
    void confirmedSubsetKeepsOtherDuplicate() {
        LocalDate date = LocalDate.of(2026, 11, 3);
        for (int i = 0; i < 3; i++) {
            seedBuy("SAME-ORDER", date);
        }
        DuplicateCleanReviewVO review = duplicateCleanService.review();
        String[] candidates = review.getGroups().getFirst().getRemoveIds().split(",");
        Long remove = Long.valueOf(candidates[0]);
        Long keep = Long.valueOf(candidates[1]);
        Long keepChange = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getHoldingId, keep)).getId();
        DuplicateCleanConfirmRequest request = new DuplicateCleanConfirmRequest();
        request.setPreviewToken(review.getPreviewToken());
        request.setRemoveHoldingIds(List.of(remove));

        DuplicateCleanResultVO result = duplicateCleanService.confirm(request);

        assertThat(result.getRemovedHoldingIds()).containsExactly(remove);
        assertThat(result.getRemovedChangeIds()).hasSize(1);
        assertThat(holdingMapper.selectOneById(keep)).isNotNull();
        assertThat(holdingChangeMapper.selectOneById(keepChange)).isNotNull();
    }

    /**
     * 普通卖出无批次关联时也能识别被扣减过的买入
     */
    @Test
    void ordinarySellWithoutHoldingIdPreventsCleanup() {
        LocalDate date = LocalDate.of(2026, 11, 3);
        seedBuy("SAME-ORDER", date);
        seedBuy("SAME-ORDER", date);
        Holding first = holdingMapper.selectListByQuery(QueryWrapper.create().orderBy(Holding::getId, true)).getFirst();
        HoldingChange original = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getHoldingId, first.getId()));
        original.setShares(new BigDecimal("1100"));
        holdingChangeMapper.update(original);
        HoldingChange sell = new HoldingChange();
        sell.setVarietyKey(KEY);
        sell.setChangeType(HoldingChangeType.SELL);
        sell.setShares(new BigDecimal("100"));
        sell.setAfterShares(new BigDecimal("2000"));
        sell.setOpenDate(date.plusDays(1));
        holdingChangeMapper.insertSelective(sell);

        assertThat(duplicateCleanService.review().getGroups()).singleElement()
                .satisfies(group -> assertThat(group.getReviewOnly()).isTrue());
    }

    /**
     * 确认前账本被修改时预览失效，整次拒绝且不删除
     */
    @Test
    @DisplayName("预览后内容改变拒绝执行")
    void changedLedgerRejectsConfirmation() {
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        DuplicateCleanReviewVO review = duplicateCleanService.review();
        Long removeId = Long.valueOf(review.getGroups().get(0).getRemoveIds());
        Holding changed = holdingMapper.selectOneById(Long.valueOf(review.getGroups().get(0).getKeepId()));
        changed.setCostPrice(new BigDecimal("1.0001"));
        holdingMapper.update(changed);
        DuplicateCleanConfirmRequest request = new DuplicateCleanConfirmRequest();
        request.setPreviewToken(review.getPreviewToken());
        request.setRemoveHoldingIds(List.of(removeId));

        assertThatThrownBy(() -> duplicateCleanService.confirm(request))
                .isInstanceOf(BusinessException.class).hasMessageContaining("已变化");
        assertThat(holdingMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(2);
        assertThat(holdingChangeMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(2);
    }

    /**
     * 看似重复但关联过部分卖出的批次仅提示复核，明确勾选也不能删除
     */
    @Test
    @DisplayName("部分卖出关联的候选拒绝确认清理")
    void partialSellAssociatedCandidateOnlyReview() {
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        Holding second = holdingMapper.selectListByQuery(QueryWrapper.create()
                .orderBy(Holding::getId, false)).get(0);
        HoldingChange sell = new HoldingChange();
        sell.setVarietyKey(KEY);
        sell.setChangeType(HoldingChangeType.SELL);
        sell.setShares(new BigDecimal("100"));
        sell.setUnitPrice(new BigDecimal("1.0000"));
        sell.setAfterShares(new BigDecimal("900"));
        sell.setOpenDate(LocalDate.of(2026, 11, 4));
        sell.setHoldingId(second.getId());
        holdingChangeMapper.insertSelective(sell);
        DuplicateCleanReviewVO review = duplicateCleanService.review();
        assertThat(review.getGroups()).hasSize(1);
        assertThat(review.getGroups().get(0).getReviewOnly()).isTrue();
        assertThat(review.getGroups().get(0).getRemoveIds()).isNotBlank();
        Long candidateId = Long.valueOf(review.getGroups().get(0).getRemoveIds());
        DuplicateCleanConfirmRequest request = new DuplicateCleanConfirmRequest();
        request.setPreviewToken(review.getPreviewToken());
        request.setRemoveHoldingIds(List.of(candidateId));

        assertThatThrownBy(() -> duplicateCleanService.confirm(request))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不在本次可确认");
        assertThat(holdingMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(2);
        assertThat(holdingChangeMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(3);
    }

    /**
     * 明确勾选一个不在本次可移除清单里的批次时整次拒绝，不删除任何行
     */
    @Test
    @DisplayName("跨范围批次主键被拒绝且零删除")
    void crossScopeHoldingIdIsRejected() {
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        seedBuy("TRADE-ORDER-SAME", LocalDate.of(2026, 11, 3));
        DuplicateCleanReviewVO review = duplicateCleanService.review();
        Long keepId = Long.valueOf(review.getGroups().get(0).getKeepId());
        DuplicateCleanConfirmRequest request = new DuplicateCleanConfirmRequest();
        request.setPreviewToken(review.getPreviewToken());
        request.setRemoveHoldingIds(List.of(keepId));

        assertThatThrownBy(() -> duplicateCleanService.confirm(request))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不在本次可确认");
        assertThat(holdingMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(2);
        assertThat(holdingChangeMapper.selectCountByQuery(QueryWrapper.create())).isEqualTo(2);
    }

    /**
     * 写入一笔同额买入批次与对应流水
     *
     * @param tradeNo 交易号
     * @param date    建仓日
     */
    private void seedBuy(String tradeNo, LocalDate date) {
        Holding holding = new Holding();
        holding.setVarietyKey(KEY);
        holding.setShares(new BigDecimal("1000"));
        holding.setCostPrice(new BigDecimal("1.0000"));
        holding.setOpenDate(date);
        holding.setStatus(HoldingStatus.HOLDING);
        holdingMapper.insertSelective(holding);
        HoldingChange change = new HoldingChange();
        change.setVarietyKey(KEY);
        change.setChangeType(HoldingChangeType.BUY);
        change.setShares(new BigDecimal("1000"));
        change.setUnitPrice(new BigDecimal("1.0000"));
        change.setAfterShares(new BigDecimal("1000"));
        change.setOpenDate(date);
        change.setHoldingId(holding.getId());
        change.setTradeNo(tradeNo);
        holdingChangeMapper.insertSelective(change);
    }
}
