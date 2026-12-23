/**
 * @neri 1
 * @id neri.festival
 * @name 节日
 * @name:en Festivals
 * @version 1.0.0
 * @author NeriPlayer
 * @description 到了节日，底部导航栏换上应景的图标，首页标题旁多一个小装饰，问候语也跟着变。播放页保持原样
 * @description:en Festive navigation icons, a small ornament next to the home title and a matching greeting. The player page stays as it is
 * @color #E4402F
 * @icon M11.1 1.8h1.8v1.8h1.6a1 1 0 0 1 1 1v1C18.8 6.5 21.2 9 21.2 12s-2.4 5.5-5.7 6.4v1a1 1 0 0 1-1 1h-1.6v1.8h-1.8v-1.8H9.5a1 1 0 0 1-1-1v-1C5.2 17.5 2.8 15 2.8 12s2.4-5.5 5.7-6.4v-1a1 1 0 0 1 1-1h1.6ZM11.3 7.4h1.4v9.2h-1.4ZM7.4 8.2c-1.3 2.3-1.3 5.3 0 7.6l1.5-.5c-.9-2-.9-4.6 0-6.6ZM16.6 8.2c1.3 2.3 1.3 5.3 0 7.6l-1.5-.5c.9-2 .9-4.6 0-6.6Z
 * @permission ui.icon
 * @permission ui.text
 * @setting {"key":"always","type":"select","title":"始终显示","title:en":"Always show","description":"选“按日期”只在节日当天换上。选某个节日就一直用它的样式","description:en":"“By date” decorates only on the day. Pick a festival to keep its style all year","default":"auto","options":[{"value":"auto","title":"按日期","title:en":"By date"},{"value":"newyear","title":"元旦","title:en":"New Year"},{"value":"spring","title":"春节","title:en":"Spring Festival"},{"value":"lantern","title":"元宵","title:en":"Lantern Festival"},{"value":"valentine","title":"情人节","title:en":"Valentine's Day"},{"value":"children","title":"儿童节","title:en":"Children's Day"},{"value":"dragon","title":"端午","title:en":"Dragon Boat Festival"},{"value":"qixi","title":"七夕","title:en":"Qixi"},{"value":"moon","title":"中秋","title:en":"Mid-Autumn Festival"},{"value":"national","title":"国庆","title:en":"National Day"},{"value":"halloween","title":"万圣节","title:en":"Halloween"},{"value":"christmas","title":"圣诞","title:en":"Christmas"}]}
 * @setting {"key":"icons","type":"switch","title":"导航栏图标","title:en":"Navigation icons","default":true}
 * @setting {"key":"badge","type":"switch","title":"首页标题装饰","title:en":"Home title ornament","default":true}
 * @setting {"key":"greeting","type":"switch","title":"首页问候语","title:en":"Home greeting","default":true}
 * @setting {"key":"newyear","type":"switch","title":"元旦","title:en":"New Year","default":true}
 * @setting {"key":"spring","type":"switch","title":"春节","title:en":"Spring Festival","default":true}
 * @setting {"key":"lantern","type":"switch","title":"元宵","title:en":"Lantern Festival","default":true}
 * @setting {"key":"valentine","type":"switch","title":"情人节","title:en":"Valentine's Day","default":true}
 * @setting {"key":"children","type":"switch","title":"儿童节","title:en":"Children's Day","default":true}
 * @setting {"key":"dragon","type":"switch","title":"端午","title:en":"Dragon Boat Festival","default":true}
 * @setting {"key":"qixi","type":"switch","title":"七夕","title:en":"Qixi","default":true}
 * @setting {"key":"moon","type":"switch","title":"中秋","title:en":"Mid-Autumn Festival","default":true}
 * @setting {"key":"national","type":"switch","title":"国庆","title:en":"National Day","default":true}
 * @setting {"key":"halloween","type":"switch","title":"万圣节","title:en":"Halloween","default":true}
 * @setting {"key":"christmas","type":"switch","title":"圣诞","title:en":"Christmas","default":true}
 */

// ---------- 日期 ----------
// 每行依次是春节、元宵、端午、七夕、中秋。按北京时间的新月时刻推算，
// 2027 和 2030 年的新月都在零点前后几分钟，常见的日历库会差一天。
const LUNAR = {
  2026: '02-17 03-03 06-19 08-19 09-25', 2027: '02-06 02-20 06-09 08-08 09-15', 2028: '01-26 02-09 05-28 08-26 10-03',
  2029: '02-13 02-27 06-16 08-16 09-22', 2030: '02-03 02-17 06-05 08-05 09-12', 2031: '01-23 02-06 06-24 08-24 10-01',
  2032: '02-11 02-25 06-12 08-12 09-19', 2033: '01-31 02-14 06-01 08-01 09-08', 2034: '02-19 03-05 06-20 08-20 09-27',
  2035: '02-08 02-22 06-10 08-10 09-16', 2036: '01-28 02-11 05-30 08-28 10-04', 2037: '02-15 03-01 06-18 08-17 09-24',
  2038: '02-04 02-18 06-07 08-07 09-13', 2039: '01-24 02-07 05-27 08-26 10-02', 2040: '02-12 02-26 06-14 08-14 09-20',
  2041: '02-01 02-15 06-03 08-03 09-10', 2042: '01-22 02-05 06-22 08-22 09-28', 2043: '02-10 02-24 06-11 08-11 09-17',
  2044: '01-30 02-13 05-31 07-31 10-05', 2045: '02-17 03-03 06-19 08-19 09-25',
}
const DAY = 24 * 60 * 60 * 1000
const shift = (date, days) => new Date(Date.parse(`${date}T00:00:00Z`) + days * DAY).toISOString().slice(0, 10)

/** 第 column 个农历节日，从前 before 天到后 after 天 */
const lunar = (column, before, after) => Object.entries(LUNAR).map(([year, days]) => {
  const date = `${year}-${days.split(' ')[column]}`
  return [shift(date, -before), shift(date, after)]
})

// ---------- 图案 ----------
// 每个图案以原点为中心，大约占 10×10；color 不写就跟着主题色走，stroke 是线宽。
const RED = '#E4402F'
const DEEP_RED = '#B3261E'
const GOLD = '#F4B63C'
const ORANGE = '#F07F1D'
const PURPLE = '#8E6BE8'
const PINK = '#F0588A'
const GREEN = '#35A060'
const BLUE = '#4B9BEF'
const CREAM = '#FFE3B0'
const INK = '#3A2430'

const dot = (x, y, r) => `M${x - r} ${y}a${r} ${r} 0 1 0 ${2 * r} 0a${r} ${r} 0 1 0 ${-2 * r} 0Z`
const fill = (color, path, more) => ({ path, color, ...more })
const line = (color, stroke, path, more) => ({ path, color, stroke, ...more })
const ring = (count, make) => Array.from({ length: count }, (_, i) => make(i * 360 / count, i))
const STAR = 'M0 -4.8L1.4 -1.6L4.8 -1.3L2.2 .9L3 4.2L0 2.4L-3 4.2L-2.2 .9L-4.8 -1.3L-1.4 -1.6Z'
const HEART = 'M0 4.4C-3.4 2 -5 .2 -5 -1.8C-5 -3.4 -3.8 -4.4 -2.5 -4.4C-1.4 -4.4 -.5 -3.8 0 -2.8C.5 -3.8 1.4 -4.4 2.5 -4.4C3.8 -4.4 5 -3.4 5 -1.8C5 .2 3.4 2 0 4.4Z'

const lantern = [
  line(GOLD, 0.8, 'M0 -5.8V-4'), line(RED, 1.1, 'M0 4V6'),
  fill(RED, 'M0 -3.6C3 -3.6 4.9 -2 4.9 0S3 3.6 0 3.6S-4.9 2 -4.9 0S-3 -3.6 0 -3.6Z'),
  line(GOLD, 0.5, 'M0 -3.4V3.4M-1.9 -3.2C-3.1 -1.2 -3.1 1.2 -1.9 3.2M1.9 -3.2C3.1 -1.2 3.1 1.2 1.9 3.2', { alpha: 0.75 }),
  fill(GOLD, 'M-2.1 -4.5H2.1V-3.2H-2.1ZM-2.1 3.2H2.1V4.5H-2.1Z'),
]
const plum = [
  ...ring(5, (rotate) => fill(PINK, dot(0, -2.7, 2.05), { rotate })),
  ...ring(5, (rotate) => line(CREAM, 0.5, 'M0 -.6V-2.6', { rotate })),
  fill(GOLD, dot(0, 0, 1.15)),
]
const fortune = [
  fill(RED, 'M0 -5.3L5.3 0L0 5.3L-5.3 0Z'), line(GOLD, 0.6, 'M0 -3.9L3.9 0L0 3.9L-3.9 0Z'),
  fill(GOLD, 'M0 -2.3C.5 -1 1 -.5 2.3 0C1 .5 .5 1 0 2.3C-.5 1 -1 .5 -2.3 0C-1 -.5 -.5 -1 0 -2.3Z'),
]
const ingot = [
  fill('#FFD56B', 'M-2.9 -.6C-2.9 -4.4 2.9 -4.4 2.9 -.6Z'),
  fill(GOLD, 'M-5.4 -1.9C-3.8 -1 -1.8 -.6 0 -.6S3.8 -1 5.4 -1.9C5.2 1.8 3.4 3.6 0 3.6S-5.2 1.8 -5.4 -1.9Z'),
  line('#FFF1C4', 0.6, 'M-3.6 .8C-2.8 2 -1.6 2.5 -.4 2.6'),
]
const pumpkin = [
  line(GREEN, 1.2, 'M0 -3C0 -4.4 .6 -5 1.7 -5.1'),
  fill('#D9620F', 'M-2.6 -3C-.8 -3 .4 -1.4 .4 .7S-.8 4.4 -2.6 4.4S-5.4 2.8 -5.4 .7S-4.4 -3 -2.6 -3ZM2.6 -3C4.4 -3 5.4 -1.4 5.4 .7S4.4 4.4 2.6 4.4S-.4 2.8 -.4 .7S.8 -3 2.6 -3Z'),
  fill(ORANGE, 'M0 -3.4C1.9 -3.4 3 -1.6 3 .6S1.9 4.7 0 4.7S-3 2.8 -3 .6S-1.9 -3.4 0 -3.4Z'),
  fill('#4A1C05', 'M-3 .2L-1.9 -1.7L-.8 .2ZM3 .2L1.9 -1.7L.8 .2ZM-3.2 1.5L-1.8 2L-.9 1.5L0 2L.9 1.5L1.8 2L3.2 1.5C2.4 3.6 -2.4 3.6 -3.2 1.5Z'),
]
const bat = [
  fill(PURPLE, 'M0 -1.6L1 -3.4L1.6 -1.3C2.8 -3 4.4 -3.4 6 -2.7C5 -1.6 4.9 -.3 5.2 1.1C4 .4 3.1 .8 2.7 2.1C1.8 1.4 .7 1.9 0 3.7C-.7 1.9 -1.8 1.4 -2.7 2.1C-3.1 .8 -4 .4 -5.2 1.1C-4.9 -.3 -5 -1.6 -6 -2.7C-4.4 -3.4 -2.8 -3 -1.6 -1.3L-1 -3.4Z'),
  fill('#FFD56B', dot(-0.65, -0.4, 0.42) + dot(0.65, -0.4, 0.42)),
]
const ghost = [
  fill('#C9B8FF', 'M-3.9 4.6V-1A3.9 3.9 0 0 1 3.9 -1V4.6L2.6 3.5L1.3 4.6L0 3.5L-1.3 4.6L-2.6 3.5Z'),
  fill(INK, `${dot(-1.4, -1, 0.75)}${dot(1.4, -1, 0.75)}M-1 1.1a1 1.3 0 1 0 2 0a1 1.3 0 1 0 -2 0Z`),
]
const hat = [
  fill(PURPLE, 'M-5.6 3.3C-3.6 2.8 -2.6 2.2 -2.2 .8L-.9 -3.4C-.5 -4.8 1.2 -5.2 2.8 -4.3L1.5 -3.1L2.2 .8C2.6 2.2 3.6 2.8 5.6 3.3C3 4.9 -3 4.9 -5.6 3.3Z'),
  fill(ORANGE, 'M-2.2 .8L-1.7 -.9C-.6 -.5 .8 -.5 1.9 -.9L2.2 .8C2.3 1.2 2.4 1.5 2.6 1.7C1 2.5 -1 2.5 -2.6 1.7C-2.4 1.5 -2.3 1.2 -2.2 .8Z'),
]
const tree = [
  fill('#8A5A34', 'M-.9 3.6H.9V5.6H-.9Z'),
  fill(GREEN, 'M0 -5L2.9 -1.7H1.8L4 1.1H2.6L5 4.1H-5L-2.6 1.1H-4L-1.8 -1.7H-2.9Z'),
  fill(RED, dot(-1.3, 2.6, 0.75) + dot(0.5, -1.3, 0.65)), fill(GOLD, dot(1.6, 2.3, 0.75) + dot(-0.9, 0.3, 0.65)),
  fill(GOLD, STAR, { y: -4.9, scale: 0.36 }),
]
const snowflake = ring(6, (rotate) => line(BLUE, 0.95, 'M0 0V-5M0 -3L-1.5 -4.3M0 -3L1.5 -4.3', { rotate }))
const gift = [
  line(GOLD, 1, 'M0 -2.6C-1 -5.2 -3.4 -5.2 -3.2 -3.8C-3.1 -2.9 -1.2 -2.6 0 -2.6C1.2 -2.6 3.1 -2.9 3.2 -3.8C3.4 -5.2 1 -5.2 0 -2.6'),
  fill(RED, 'M-4.1 -.6H4.1V3.9A.9 .9 0 0 1 3.2 4.8H-3.2A.9 .9 0 0 1 -4.1 3.9Z'),
  fill(DEEP_RED, 'M-4.9 -2.6H4.9V-.4H-4.9Z'), fill(GOLD, 'M-.9 -2.6H.9V4.8H-.9Z'),
]
const bell = [
  fill('#C98A1B', dot(0, 3.5, 1.2)), line(GOLD, 1, 'M0 -5.2V-4'),
  fill(GOLD, 'M-4.6 3.2C-3.2 1.9 -3.3 .4 -3 -1.4C-2.7 -3.3 -1.6 -4.3 0 -4.3S2.7 -3.3 3 -1.4C3.3 .4 3.2 1.9 4.6 3.2Z'),
  line('#FFF1C4', 0.6, 'M-1.6 -1.6C-1.9 -.8 -1.9 0 -2 .8'),
]
const firework = [
  ...ring(8, (rotate, i) => line([GOLD, PINK, BLUE, ORANGE][i % 4], 1, 'M0 -1.8V-3.7', { rotate })),
  ...ring(8, (rotate, i) => fill([GOLD, PINK, BLUE, ORANGE][i % 4], dot(0, -5, 0.6), { rotate })), fill(GOLD, dot(0, 0, 0.8)),
]
const star = [fill(GOLD, STAR)]
const midnight = [
  fill(BLUE, dot(0, 0, 4.8)), fill('#FFFFFF', dot(0, 0, 3.7)), line(INK, 0.9, 'M0 .4V-2.6M0 .4L.9 -1.7'), fill(RED, dot(0, 0.4, 0.6)),
]
const fullMoon = [fill('#FFCF5C', dot(0, 0, 4.6)), fill('#E9A93A', dot(-1.6, -1.2, 1.1) + dot(1.5, 0.6, 1.4) + dot(-1, 2.4, 0.7), { alpha: 0.75 })]
const riceBalls = [
  fill('#F3DCB8', dot(-2.4, -0.9, 1.9) + dot(2.4, -0.9, 1.9)), fill('#FFB0C1', dot(0, -1.7, 2)),
  fill(RED, 'M-5.4 -.1H5.4C5.2 2.6 3.8 4.2 2 4.6H-2C-3.8 4.2 -5.2 2.6 -5.4 -.1Z'), line(GOLD, 0.7, 'M-4.2 1.5C-2 2.3 2 2.3 4.2 1.5'),
]
const skyLantern = [
  fill(ORANGE, 'M-2.9 -4.4C-1.2 -5.3 1.2 -5.3 2.9 -4.4C4.2 -2 3.6 1.4 2.6 4H-2.6C-3.6 1.4 -4.2 -2 -2.9 -4.4Z'),
  fill('#FFDB7A', 'M0 -.8C1.4 .6 1.9 2.4 1.7 4H-1.7C-1.9 2.4 -1.4 .6 0 -.8Z'), line(DEEP_RED, 0.8, 'M-2.6 4.1H2.6'),
]
const heart = [fill(PINK, HEART), line('#FFD3E0', 0.8, 'M-3.4 -1.8C-3.4 -2.5 -2.9 -2.9 -2.3 -2.9')]
const hearts = [fill(PINK, HEART, { x: -1.2, y: 0.9, scale: 0.78, rotate: -10 }), fill(RED, HEART, { x: 3, y: -2.6, scale: 0.42, rotate: 14 })]
const letter = [
  fill('#FFC7D6', 'M-4.2 -3.3H4.2A.9 .9 0 0 1 5.1 -2.4V2.6A.9 .9 0 0 1 4.2 3.5H-4.2A.9 .9 0 0 1 -5.1 2.6V-2.4A.9 .9 0 0 1 -4.2 -3.3Z'),
  line('#E98BA8', 0.6, 'M-4.7 -2.6L0 .9L4.7 -2.6'), fill(RED, HEART, { y: 0.7, scale: 0.42 }),
]
const tulip = [
  line(GREEN, 1, 'M0 .8V5.2'), fill(GREEN, 'M0 5C1.9 4.8 3.3 3.3 3.5 1.5C1.6 1.8 .2 3.1 0 5Z'),
  fill(PINK, 'M0 1.6C-3.4 1.6 -3.9 -1.6 -3.2 -4.6L-1.5 -3L0 -5.2L1.5 -3L3.2 -4.6C3.9 -1.6 3.4 1.6 0 1.6Z'),
]
const balloon = [
  line(BLUE, 0.6, 'M0 2.4C-1 3.4 1 4.4 0 5.6'), fill(DEEP_RED, 'M0 1.9L1 3H-1Z'),
  fill(RED, 'M0 -5.2C2.5 -5.2 3.9 -3.4 3.9 -1.4C3.9 .8 1.8 2.3 0 2.3S-3.9 .8 -3.9 -1.4C-3.9 -3.4 -2.5 -5.2 0 -5.2Z'),
  line('#FFC9C2', 0.7, 'M-2.4 -1.8C-2.4 -2.8 -1.9 -3.4 -1.1 -3.7'),
]
const pinwheel = [
  line('#A8794B', 0.9, 'M0 0V5.8'),
  ...ring(4, (rotate, i) => fill([RED, GOLD, GREEN, BLUE][i], 'M0 0V-4.6C1.9 -4.6 3.3 -3.3 3.3 -1.6C3.3 -.6 1.6 -.1 0 0Z', { rotate })), fill('#FFFFFF', dot(0, 0, 0.8)),
]
const kite = [
  line(PURPLE, 0.7, 'M0 3C1.4 3.6 -1.2 4.6 .4 5.8'), fill(ORANGE, 'M0 -5.2L3.8 -1.2L0 3.4L-3.8 -1.2Z'),
  fill(GOLD, 'M0 -5.2V-1.2H-3.8ZM0 -1.2H3.8L0 3.4Z'),
]
const lollipop = [line('#C9A27A', 1, 'M0 2V6'), fill(PINK, dot(0, -1.3, 3.8)), line('#FFFFFF', 0.8, 'M0 -1.3C.6 -2.2 1.8 -1.6 1.5 -.4C1.2 .9 -.6 1.1 -1.6 .1C-2.7 -1.1 -2 -3.2 -.4 -3.8C.8 -4.2 2.2 -3.7 2.9 -2.6')]
const zongzi = [
  fill(GREEN, 'M0 -4.9C.8 -4.9 1.4 -4.4 1.8 -3.6L5 2.4C5.7 3.7 4.9 4.6 3.6 4.6H-3.6C-4.9 4.6 -5.7 3.7 -5 2.4L-1.8 -3.6C-1.4 -4.4 -.8 -4.9 0 -4.9Z'),
  fill('#4FBF78', 'M0 -4.9C.8 -4.9 1.4 -4.4 1.8 -3.6L3.4 -.6L-2.4 4.6H-3.6C-4.9 4.6 -5.7 3.7 -5 2.4L-1.8 -3.6C-1.4 -4.4 -.8 -4.9 0 -4.9Z'),
  line(CREAM, 0.7, 'M-3.4 -.6L4.2 2.6M3.4 -.6L-4.2 2.6'),
]
const bamboo = [
  fill(GREEN, 'M-5 4.2C-4.8 -.8 -1 -4.6 4.9 -4.9C4.9 .8 1 4.4 -5 4.2Z'), line('#BFE8C8', 0.6, 'M-4.2 3.4C-1.6 1.2 1.2 -1.4 3.8 -3.8'),
]
const boat = [
  line(GOLD, 0.8, 'M-2.2 -.2V-3.4M.8 -.2V-3.4'), fill(GOLD, 'M-2.2 -4L0 -3.2L-2.2 -2.2ZM.8 -4L3 -3.2L.8 -2.2Z'),
  fill(RED, 'M-5.6 -1.6C-4.8 -.2 -3.2 .1 -1.6 .1H2C3.6 .1 4.6 -.8 5 -2.6L5.9 -1.6C5.9 1.4 4 3 1 3H-1.6C-4 3 -5.6 1.2 -5.6 -1.6Z'),
  line(BLUE, 0.9, 'M-5.2 4.4C-3.9 3.6 -2.6 3.6 -1.3 4.4S1.3 5.2 2.6 4.4S4.6 3.7 5.4 4'),
]
const sachet = [
  line(GOLD, 0.8, 'M0 -3V-5.6'), fill(PURPLE, 'M-1.4 -2.4C-3.8 -1 -4.6 .8 -4 2.4C-3.4 4 -1.6 4 0 4S3.4 4 4 2.4C4.6 .8 3.8 -1 1.4 -2.4Z'),
  fill(GOLD, 'M-1.7 -3.2H1.7V-1.9H-1.7Z'), fill(CREAM, 'M0 -.6C.4 .4 .8 .8 1.8 1.2C.8 1.6 .4 2 0 3C-.4 2 -.8 1.6 -1.8 1.2C-.8 .8 -.4 .4 0 -.6Z'),
  line(GOLD, 0.8, 'M-1 4V5.6M1 4V5.6'),
]
const crescent = [
  fill(GOLD, 'M1.6 -5C-1.8 -5 -4.6 -2.6 -4.6 .4S-1.8 5.2 1.6 5.2C2.6 5.2 3.4 5 4.2 4.6C1.6 4 -.2 2.4 -.2 .1S1.6 -4 4.2 -4.6C3.4 -4.9 2.6 -5 1.6 -5Z'),
  fill(PINK, STAR, { x: 3.1, y: -0.2, scale: 0.42 }),
]
const twinStars = [fill(BLUE, STAR, { x: -2, y: 1.6, scale: 0.66, rotate: -8 }), fill(PINK, STAR, { x: 2.7, y: -2.2, scale: 0.52, rotate: 10 })]
const magpie = [
  fill('#4C6FD6', 'M-5.6 3.4L-2.6 .4C-2.4 -1.8 -.8 -3.8 1.6 -3.8C3 -3.8 3.9 -3 4.1 -1.9L5.8 -1.4L4.1 -.8C3.8 1.8 1.8 3.6 -1 3.6C-2 3.6 -2.8 3.4 -3.4 3Z'),
  fill('#FFFFFF', 'M3.6 .4C3 2.2 1.4 3.4 -.8 3.5C-.4 1.8 1.4 .4 3.6 .4Z'), fill('#FFFFFF', dot(2.4, -2.1, 0.6)),
]
const rabbit = [
  fill('#EFC8A4', 'M-2.6 -1C-4 -3 -3.8 -5.6 -2.6 -5.7C-1.3 -5.8 -.7 -3.6 -.7 -1.4ZM2.6 -1C4 -3 3.8 -5.6 2.6 -5.7C1.3 -5.8 .7 -3.6 .7 -1.4Z'),
  fill(PINK, 'M-2.4 -2.2C-3 -3.4 -2.9 -4.7 -2.5 -4.7C-2 -4.7 -1.6 -3.4 -1.6 -2.2ZM2.4 -2.2C3 -3.4 2.9 -4.7 2.5 -4.7C2 -4.7 1.6 -3.4 1.6 -2.2Z', { alpha: 0.75 }),
  fill('#EFC8A4', 'M0 -2C3 -2 4.4 -.2 4.4 1.7S2.8 5 0 5S-4.4 3.6 -4.4 1.7S-3 -2 0 -2Z'),
  fill(INK, dot(-1.7, 1.1, 0.62) + dot(1.7, 1.1, 0.62)), fill(PINK, 'M-.7 2.2H.7L0 3Z'),
]
const mooncake = [
  ...ring(8, (rotate) => fill('#C97A2B', dot(0, -3.7, 1.35), { rotate })), fill('#E09A45', dot(0, 0, 3.9)),
  line('#A85F1C', 0.6, dot(0, 0, 2.8)), ...ring(4, (rotate) => fill('#A85F1C', 'M0 0C-1.1 -.8 -1 -2.1 0 -2.3C1 -2.1 1.1 -.8 0 0Z', { rotate })),
]
const osmanthus = [...ring(4, (rotate) => fill('#FFC233', dot(0, -2.6, 2.1), { rotate: rotate + 45 })), fill(ORANGE, dot(0, 0, 1.1))]
const flag = [
  line('#B98A5A', 0.9, 'M-4.2 -5V5.4'), fill(RED, 'M-4.2 -4.7C-2 -5.6 .4 -3.8 5 -4.7V1.5C.4 2.4 -2 .6 -4.2 1.5Z'), fill(GOLD, STAR, { x: -1.4, y: -1.9, scale: 0.4 }),
]
const redStar = [fill(RED, STAR), fill(GOLD, STAR, { scale: 0.45 })]

// ---------- 导航图标 ----------
// 外形还是原来的房子、放大镜、唱片夹和齿轮，看一眼就知道是哪一页，只把中间换成节日图案。
// 未选中用线条，选中时填实，并在图案周围留出一圈空隙。
const GEAR = (() => {
  const point = (angle, radius) => `${(12 + radius * Math.sin(angle)).toFixed(2)} ${(12 - radius * Math.cos(angle)).toFixed(2)}`
  const step = Math.PI / 4
  return ring(8, (_, i) => {
    const at = i * step
    return `${i ? 'L' : 'M'}${point(at - 0.21, 10.1)}A10.1 10.1 0 0 1 ${point(at + 0.21, 10.1)}L${point(at + 0.3, 8.3)}A8.3 8.3 0 0 1 ${point(at + step - 0.3, 8.3)}`
  }).join('') + 'Z'
})()
const FRAMES = {
  'nav.home': { shape: 'M10.9 3.2A1.8 1.8 0 0 1 13.1 3.2L20.3 8.9A1.8 1.8 0 0 1 21 10.3V19.2A1.8 1.8 0 0 1 19.2 21H4.8A1.8 1.8 0 0 1 3 19.2V10.3A1.8 1.8 0 0 1 3.7 8.9Z', x: 12, y: 13.7, gap: 6.2, scale: 0.98 },
  'nav.explore': { shape: dot(10.4, 10.4, 7.4), extra: 'M15.9 15.9L21 21', x: 10.4, y: 10.4, scale: 0.98 },
  'nav.library': { shape: 'M8.4 2.8H19.6A1.6 1.6 0 0 1 21.2 4.4V15.6A1.6 1.6 0 0 1 19.6 17.2H8.4A1.6 1.6 0 0 1 6.8 15.6V4.4A1.6 1.6 0 0 1 8.4 2.8Z', extra: 'M3 7V19.2A1.8 1.8 0 0 0 4.8 21H17', x: 14, y: 10, gap: 6, scale: 1 },
  'nav.settings': { shape: GEAR, x: 12, y: 12, gap: 6.4, scale: 0.98 },
}
const tidy = (value) => Math.round(value * 100) / 100
const place = (art, x, y, scale) => art.map((layer) => {
  // 图案自己也可能带位置和大小，先算完自己的再整体缩放
  const { x: dx = 0, y: dy = 0, scale: own = 1 } = layer
  return { ...layer, x: tidy(x + dx * scale), y: tidy(y + dy * scale), scale: tidy(own * scale) }
})
const navIcon = ({ shape, extra, x, y, gap, scale }, art) => {
  const lines = (stroke) => [shape, extra].filter(Boolean).map((path) => ({ path, stroke }))
  const inside = place(art, x, y, scale)
  const solid = gap ? [{ path: shape + dot(x, y, gap), evenOdd: true }, ...(extra ? [{ path: extra, stroke: 2.3 }] : [])] : lines(2.4)
  return { layers: [...lines(1.6), ...inside], selected: [...solid, ...inside] }
}

// ---------- 每个节日 ----------
// art 依次用在首页、探索、媒体库和设置，第一个也放在首页标题旁边
const FESTIVALS = {
  newyear: { dates: [['12-31', '01-01']], zh: '新年快乐', en: 'Happy New Year', art: [firework, star, gift, midnight] },
  spring: { dates: lunar(0, 1, 7), zh: '新春快乐', en: 'Happy Spring Festival', art: [lantern, plum, fortune, ingot] },
  lantern: { dates: lunar(1, 0, 0), zh: '元宵快乐', en: 'Happy Lantern Festival', art: [riceBalls, fullMoon, lantern, skyLantern] },
  valentine: { dates: ['02-14'], zh: '情人节快乐', en: "Happy Valentine's Day", art: [heart, hearts, letter, tulip] },
  children: { dates: ['06-01'], zh: '儿童节快乐', en: "Happy Children's Day", art: [balloon, pinwheel, kite, lollipop] },
  dragon: { dates: lunar(2, 0, 0), zh: '端午安康', en: 'Happy Dragon Boat Festival', art: [zongzi, bamboo, boat, sachet] },
  qixi: { dates: lunar(3, 0, 0), zh: '七夕快乐', en: 'Happy Qixi', art: [crescent, twinStars, magpie, heart] },
  moon: { dates: lunar(4, 1, 1), zh: '中秋快乐', en: 'Happy Mid-Autumn Festival', art: [rabbit, fullMoon, mooncake, osmanthus] },
  national: { dates: [['10-01', '10-03']], zh: '国庆快乐', en: 'Happy National Day', art: [flag, redStar, lantern, firework] },
  halloween: { dates: [['10-30', '10-31']], zh: '万圣节快乐', en: 'Happy Halloween', art: [pumpkin, bat, ghost, hat] },
  christmas: { dates: [['12-24', '12-25']], zh: '圣诞快乐', en: 'Merry Christmas', art: [tree, snowflake, gift, bell] },
}

const GREETINGS = ['morning', 'noon', 'afternoon', 'evening'].map((time) => `home_greeting_${time}`)
const greet = (text) => Object.fromEntries(GREETINGS.map((name) => [name, text]))

function look({ zh, en, art }, { icons, badge, greeting }) {
  return {
    icons: {
      ...(icons ? Object.fromEntries(Object.entries(FRAMES).map(([slot, frame], i) => [slot, navIcon(frame, art[i])])) : {}),
      ...(badge ? { 'home.title': { layers: place(art[0], 12, 12, 1.85) } } : {}),
    },
    texts: greeting ? { '*': greet(en), zh: greet(zh) } : {},
  }
}

function apply() {
  const settings = neri.settings.all()
  const chosen = FESTIVALS[settings.always]
  // 固定某个节日时每天都生效；否则把日期交给应用，到了那天由应用切换，不需要运行这个脚本
  neri.ui.schedule(chosen
    ? [{ dates: [['01-01', '12-31']], ...look(chosen, settings) }]
    : Object.entries(FESTIVALS).filter(([id]) => settings[id])
      .map(([, festival]) => ({ dates: festival.dates, ...look(festival, settings) })))
}
apply()
neri.settings.onChange(apply)
