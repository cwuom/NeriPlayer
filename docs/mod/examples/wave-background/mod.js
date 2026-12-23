/**
 * @neri 1
 * @id com.example.wave-background
 * @name %name%
 * @version 1.0.0
 * @author NeriPlayer
 * @description %description%
 * @color #3F8FB5
 * @icon M2 9C5 5 8 5 12 9S19 13 22 9V12C19 16 16 16 12 12S5 8 2 12ZM2 16C5 12 8 12 12 16S19 20 22 16V19C19 23 16 23 12 19S5 15 2 19Z
 * @permission ui.background
 * @setting {"key":"palette","type":"select","title":"%palette.title%","default":"sea","options":[{"value":"sea","title":"%palette.sea%"},{"value":"dusk","title":"%palette.dusk%"},{"value":"moss","title":"%palette.moss%"}]}
 * @setting {"key":"height","type":"slider","title":"%height%","min":0.2,"max":1,"step":0.05,"default":0.6}
 */

// 着色器单独放在 looks/waves.agsl，编辑器按 AGSL 显示它，出错时说的也是那个文件的行号。
// 颜色在 looks/palettes.json，加一组不用动代码：再到清单的 options 里加一项就行。

import shader from './looks/waves.agsl'
import palettes from './looks/palettes.json'

function apply() {
  const colors = palettes[neri.settings.get('palette')] ?? palettes.sea
  neri.ui.background({ shader, uniforms: { ...colors, height: neri.settings.get('height') } })
}

apply()
neri.settings.onChange(apply)
