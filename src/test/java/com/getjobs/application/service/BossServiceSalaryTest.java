package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.getjobs.application.entity.BossJobDataEntity;
import com.getjobs.application.mapper.BossJobDataMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BossServiceSalaryTest {
    private BossService service;

    @BeforeEach
    void setUp() {
        BossJobDataMapper mapper = mock(BossJobDataMapper.class);
        when(mapper.selectList(any(Wrapper.class))).thenReturn(List.of(
                job("3.5-5.5K·13薪"), job("10-15K"), job("20-30K"), job("面议")));
        service = new BossService(null, null, null, null, mapper, null);
    }

    private BossJobDataEntity job(String salary) {
        BossJobDataEntity job = new BossJobDataEntity();
        job.setSalary(salary);
        return job;
    }

    @ParameterizedTest
    @CsvSource({
            "3.5K, 3.5, 3.5, 12, 42000",
            "3.5-5.5K, 3.5, 5.5, 12, 54000",
            "3.5-5.5K·13薪, 3.5, 5.5, 13, 58500",
            "3-5.5k, 3, 5.5, 12, 51000",
            "3.25-5.5K, 3.25, 5.5, 12, 52500",
            "约3.5-5.5K/月, 3.5, 5.5, 12, 54000",
            "3-5K, 3, 5, 12, 48000",
            "20-40K, 20, 40, 12, 360000",
            "35-65K·16薪, 35, 65, 16, 800000",
            "30K·15薪, 30, 30, 15, 450000",
            "30-60K-13薪, 30, 60, 13, 585000"
    })
    void parsesSalary(String raw, double min, double max, int months, long annual) {
        BossService.SalaryInfo info = BossService.parseSalary(raw);
        assertNotNull(info);
        assertEquals(min, info.minK, 0.000001);
        assertEquals(max, info.maxK, 0.000001);
        assertEquals(months, info.months);
        assertEquals((min + max) / 2, info.medianK, 0.000001);
        assertEquals(annual, info.annualTotal);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"面议", "薪资面议", "3.5.5K"})
    void rejectsUnknownSalary(String raw) {
        assertNull(BossService.parseSalary(raw));
    }

    @Test
    void statsUseDecimalMediansAndIgnoreNegotiableSalary() {
        BossService.StatsResponse stats = service.getBossStats(
                null, null, null, null, null, null, null, false);
        assertEquals(4, stats.kpi.total);
        assertEquals(14.0, stats.kpi.avgMonthlyK);
        assertEquals(List.of(1L, 1L, 0L, 0L, 1L),
                stats.charts.salaryBuckets.stream().map(b -> b.value).toList());
        assertEquals(List.of("0-10K", "10-15K", "15-20K", "20-25K", ">=25K"),
                stats.charts.salaryBuckets.stream().map(b -> b.bucket).toList());
    }

    @Test
    void listAndExportPagesIncludeLowRangeAndExcludeHighRange() {
        // CSV export fetches the same list endpoint with size=1000.
        for (int size : List.of(20, 1000)) {
            BossService.PagedResult low = service.listBossJobs(
                    null, null, null, null, 3.0, 6.0, null, 1, size, false);
            assertEquals(1, low.total);
            assertEquals("3.5-5.5K·13薪", low.items.getFirst().getSalary());
            assertEquals(0, service.listBossJobs(
                    null, null, null, null, 40.0, 50.0, null, 1, size, false).total);
        }
        BossService.StatsResponse lowStats = service.getBossStats(
                null, null, null, null, 3.0, 6.0, null, false);
        assertEquals(1, lowStats.kpi.total);
        assertEquals(4.5, lowStats.kpi.avgMonthlyK);
        assertEquals(1, lowStats.charts.salaryBuckets.getFirst().value);
        assertEquals(0, service.getBossStats(
                null, null, null, null, 40.0, 50.0, null, false).kpi.total);
    }
}
