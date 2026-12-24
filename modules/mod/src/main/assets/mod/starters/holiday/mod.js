/**
 * @neri 1
 * @id starter.holiday
 * @name 节日外观
 * @name:en Holiday look
 * @description 到了指定的日子自动换上图标、文字和背景，过后自动换回来
 * @description:en Changes icons, text and background on chosen dates and back afterwards
 * @color #D94F6B
 * @icon M12 2L14.600 8.300L21.500 8.900L16.300 13.400L17.900 20.100L12 16.500L6.100 20.100L7.700 13.400L2.500 8.900L9.400 8.300Z
 * @permission ui.icon
 * @permission ui.text
 * @permission ui.background
 * @result 平时没有变化，到了你写的日子自动换上节日外观
 * @result:en Nothing changes on ordinary days. On the dates you choose the festive look appears
 * @needs 节日的日期，农历节日要写出每年对应的公历日期
 * @needs:en The dates. Festivals of the lunar calendar need the date for each year
 */

const STAR = 'M12 3L14.300 9.200L20.900 9.500L15.700 13.600L17.500 20L12 16.300L6.500 20L8.300 13.600L3.100 9.500L9.700 9.200Z'

//zh 日期由应用判断，到了那天不需要运行这个脚本
//en The app checks the date itself, the script does not run on that day
neri.ui.schedule([{
  //zh TODO: 换成你的日期。'12-25' 每年都算，['12-24', '12-26'] 是一段时间，'2027-02-06' 只算那一年
  //en TODO: change the dates. '12-25' is every year, ['12-24', '12-26'] is a range, '2027-02-06' is that day only
  dates: [['12-24', '12-26']],
  icons: { 'home.title': { path: STAR, color: '#F4B63C' } },
  texts: { zh: { home_greeting_evening: '节日快乐' }, '*': { home_greeting_evening: 'Happy holidays' } },
  background: { colors: ['#1F6B4A', '#C7383F', '#F1D9A0'] },
}])
