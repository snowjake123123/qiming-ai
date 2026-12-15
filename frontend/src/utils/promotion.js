// 后端 discountRate 存 0~100 的百分比：85 表示家长看到的 8.5 折。
// 展示层统一除以 10，避免把 85 直接显示成「85 折」。
export const discountText = (rate) => {
  const value = Number(rate)
  if (!Number.isFinite(value) || value <= 0) return '未设置'
  // 最多保留两位：85 -> 8.5，8.5 -> 0.85，不能用一位小数把低折扣四舍五入错
  const zhe = Number((value / 10).toFixed(2))
  return `${zhe} 折`
}

const plainNumber = (value) => {
  const num = Number(value)
  return Number.isFinite(num) ? String(num) : ''
}

// 兼容旧接口直接返回的 ruleText（其中可能已拼成「打 85 折」）。
// 已是 8.5 这类小于 10 的折数时保持不变，避免后端修复后被重复除以 10。
export const promotionRuleText = (promotion) => {
  if (!promotion) return ''
  const raw = promotion.ruleText || ''
  // 公开商城的精简方案可能不返回 type，此时仅按「打 N 折」文案识别，其他类型原样保留
  const looksLikeDiscount = !promotion.type && /打\s*\d+(?:\.\d+)?\s*折/.test(raw)
  if (promotion.type !== 'FULL_DISCOUNT' && !looksLikeDiscount) return raw

  if (promotion.discountRate !== null && promotion.discountRate !== undefined
    && promotion.discountRate !== '') {
    const threshold = plainNumber(promotion.thresholdAmount)
    const prefix = Number(threshold) > 0 ? `满 ${threshold} 元` : ''
    return `${prefix}${prefix ? '，' : ''}打 ${discountText(promotion.discountRate)}`
  }

  return String(raw).replace(/打\s*(\d+(?:\.\d+)?)\s*折/g, (match, value) => {
    const num = Number(value)
    if (num > 0 && num < 10) return match
    return `打 ${discountText(num)}`
  })
}
