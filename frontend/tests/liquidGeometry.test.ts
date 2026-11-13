import assert from 'node:assert/strict'
import test from 'node:test'
import { LIQUID_IMPACT, liquidPath } from '../src/services/liquidGeometry.ts'

test('手机、平板和桌面的液体轮廓可重复计算，全程不产生非法坐标', () => {
  for (const [width, height] of [[390, 844], [768, 1024], [1440, 960]]) {
    for (const x of [0, width / 2, width]) {
      for (let frame = 0; frame <= 120; frame++) {
        const progress = frame / 120
        const path = liquidPath(progress, width!, height!, x!, height! * 0.2)
        assert.match(path, /^M/)
        assert.doesNotMatch(path, /NaN|Infinity|undefined/)
        assert.equal(path, liquidPath(progress, width!, height!, x!, height! * 0.2))
      }
    }
  }
})

test('落地后才出现水池，结束时水面越过视口顶部', () => {
  assert.doesNotMatch(liquidPath(LIQUID_IMPACT - 0.01, 390, 844, 350, 50), /C/)
  const filled = liquidPath(1, 390, 844, 350, 50)
  const firstY = Number(filled.match(/^M-24\.00,(-?[\d.]+)C/)?.[1])
  assert.ok(firstY < -30, '结束时连同涟漪一起越过顶部，而不是要求波浪恰好为整数坐标')
  assert.match(filled, /L414,872L-24,872Z$/)
})
