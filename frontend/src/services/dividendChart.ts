/**
 * 股息率走势图的数据装配，把序列拼成 ECharts option；只做取值与格式化，不负责实例与生命周期
 */

/** 走势上的一点，日期与股息率成对出现 */
export interface DividendTrendPoint {
  /** 数据日期，YYYY-MM-DD */
  date: string
  /** 股息率，百分点 */
  yieldValue: number
}

/** 图表用色，全部取自主题 token；深浅色切换后要重新读取并重绘 */
export interface DividendChartTheme {
  line: string
  axisLabel: string
  axisLine: string
  splitLine: string
  crosshair: string
  tooltipBg: string
  tooltipBorder: string
  tooltipText: string
  tooltipSub: string
}

/**
 * 从根元素读主题 token，取不到时回落到浅色值
 *
 * @returns 图表用色
 */
export function readDividendChartTheme(): DividendChartTheme {
  const style = getComputedStyle(document.documentElement)
  const read = (name: string, fallback: string): string =>
    style.getPropertyValue(name).trim() || fallback
  return {
    line: read('--cat-dividend', '#a6405c'),
    axisLabel: read('--t4', '#a0968a'),
    axisLine: read('--hair-3', 'rgba(31, 27, 22, 0.2)'),
    splitLine: read('--hair', 'rgba(31, 27, 22, 0.085)'),
    crosshair: read('--hair-3', 'rgba(31, 27, 22, 0.2)'),
    tooltipBg: read('--s1', '#fcfaf7'),
    tooltipBorder: read('--hair-2', 'rgba(31, 27, 22, 0.135)'),
    tooltipText: read('--t1', '#1f1b16'),
    tooltipSub: read('--t3', '#7b7065'),
  }
}

/**
 * 给十六进制色追加透明度，rgb/rgba 原样返回
 *
 * @param color 颜色
 * @param alpha 透明度，0~1
 * @returns 颜色
 */
function withAlpha(color: string, alpha: number): string {
  if (!/^#[0-9a-f]{6}$/i.test(color)) {
    return color
  }
  const ratio = Math.round(Math.min(Math.max(alpha, 0), 1) * 255)
  return `${color}${ratio.toString(16).padStart(2, '0')}`
}

/**
 * 拼股息率走势的 option：一条折线加十字准星，悬停给出该期日期、数值与「较现在」
 *
 * @param points 序列，按日期升序
 * @param theme  图表用色
 * @returns ECharts option
 */
export function buildDividendOption(
  points: DividendTrendPoint[],
  theme: DividendChartTheme,
): Record<string, unknown> {
  const dates = points.map((point) => point.date)
  const values = points.map((point) => point.yieldValue)
  const last = values.length ? (values[values.length - 1] ?? null) : null
  // 只有三十来期时不放缩放条，点太密才给，免得这一行被控件占去大半
  const zoomable = points.length > 60
  return {
    animation: false,
    grid: { left: 46, right: 58, top: 12, bottom: zoomable ? 34 : 22 },
    tooltip: {
      trigger: 'axis',
      confine: true,
      backgroundColor: theme.tooltipBg,
      borderColor: theme.tooltipBorder,
      borderWidth: 1,
      padding: [7, 10],
      textStyle: { color: theme.tooltipText, fontSize: 11.5 },
      extraCssText: 'border-radius:8px;box-shadow:0 6px 18px rgba(0,0,0,0.08)',
      axisPointer: {
        type: 'line',
        lineStyle: { color: theme.crosshair, width: 1, type: 'dashed' },
        label: { backgroundColor: theme.tooltipBg, color: theme.tooltipSub, fontSize: 10 },
      },
      formatter: (params: unknown) => tooltipOf(params, points, last, theme),
    },
    xAxis: {
      type: 'category',
      data: dates,
      boundaryGap: false,
      axisLine: { lineStyle: { color: theme.axisLine } },
      axisTick: { show: false },
      axisLabel: {
        color: theme.axisLabel,
        fontSize: 10,
        hideOverlap: true,
        // 轴上一律只留月日，年份由说明行给出，避免标签互相挤压
        formatter: (value: string) => value.slice(5),
      },
    },
    yAxis: {
      type: 'value',
      scale: true,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: { color: theme.axisLabel, fontSize: 10, formatter: '{value}%' },
      splitLine: { lineStyle: { color: theme.splitLine } },
    },
    series: [
      {
        name: '股息率',
        type: 'line',
        data: values,
        smooth: false,
        symbol: 'circle',
        symbolSize: 7,
        showSymbol: false,
        lineStyle: { width: 1.8, color: theme.line },
        itemStyle: { color: theme.line },
        emphasis: {
          focus: 'series',
          scale: 1.3,
          itemStyle: { borderWidth: 2, borderColor: theme.tooltipBg },
        },
        areaStyle: {
          color: {
            type: 'linear',
            x: 0,
            y: 0,
            x2: 0,
            y2: 1,
            colorStops: [
              { offset: 0, color: withAlpha(theme.line, 0.22) },
              { offset: 1, color: withAlpha(theme.line, 0) },
            ],
          },
        },
        // 右端直接标出最新一期，静止时也能读到现值和它所在的高度
        endLabel: {
          show: true,
          fontSize: 10.5,
          color: theme.line,
          formatter: (params: { value?: number | string }) => `${Number(params.value).toFixed(2)}%`,
        },
        // 现在这一档画一条虚线，历史各期在它上方还是下方一眼可分
        markLine:
          last === null
            ? undefined
            : {
                symbol: 'none',
                silent: true,
                lineStyle: { color: theme.crosshair, width: 1, type: 'dashed' },
                label: { show: false },
                data: [{ yAxis: last }],
              },
      },
    ],
    dataZoom: zoomable
      ? [
          { type: 'inside', start: 0, end: 100 },
          { type: 'slider', height: 12, bottom: 6, start: 0, end: 100 },
        ]
      : undefined,
  }
}

/**
 * 悬停提示内容：日期、该期股息率与相对现在的高低
 *
 * @param params 图表的回调入参
 * @param points 序列
 * @param last   最新一期数值
 * @param theme  图表用色
 * @returns 提示 HTML
 */
function tooltipOf(
  params: unknown,
  points: DividendTrendPoint[],
  last: number | null,
  theme: DividendChartTheme,
): string {
  const list = Array.isArray(params) ? params : [params]
  const index = (list[0] as { dataIndex?: number } | undefined)?.dataIndex ?? -1
  const point = points[index]
  if (!point) {
    return ''
  }
  const delta = last === null ? null : point.yieldValue - last
  const deltaText =
    delta === null || Math.abs(delta) < 0.005
      ? '与现在持平'
      : `较现在 ${delta > 0 ? '+' : ''}${delta.toFixed(2)} 个百分点`
  return [
    `<div style="font-size:10.5px;color:${theme.tooltipSub}">${point.date}</div>`,
    `<div style="margin-top:2px;font-size:13px;font-weight:650;color:${theme.tooltipText}">${point.yieldValue.toFixed(2)}%</div>`,
    `<div style="margin-top:2px;font-size:10.5px;color:${theme.tooltipSub}">${deltaText}</div>`,
  ].join('')
}
