export const LIQUID_IMPACT = 0.26

const clamp = (value: number) => Math.max(0, Math.min(1, value))
const smooth = (value: number) => { const t = clamp(value); return t * t * (3 - 2 * t) }
const n = (value: number) => value.toFixed(2)

function drop(x: number, y: number, radius: number) {
  return `M${n(x - radius)},${n(y)}a${n(radius)},${n(radius)} 0 1 1 ${n(radius * 2)},0a${n(radius)},${n(radius)} 0 1 1 ${n(-radius * 2)},0Z`
}

/** 同一条路径中的子轮廓均顺时针，交叠处保持填充，不产生镂空。 */
export function liquidPath(progress: number, width: number, height: number, originX: number, originY: number) {
  const p = clamp(progress)
  const time = p * 5
  const x = Math.max(12, Math.min(width - 12, originX))
  const y = Math.max(0, Math.min(height - 12, originY))
  const bottom = height + 28
  const tip = y + (bottom - y) * Math.pow(clamp(p / LIQUID_IMPACT), 1.65)
  const taper = 1 - smooth((p - 0.65) / 0.2)
  const columnWidth = Math.min(8, Math.max(4, width * 0.005)) * taper
  let path = ''

  if (columnWidth > 0.05) {
    const left: string[] = []
    const right: string[] = []
    for (let index = 0; index <= 22; index++) {
      const u = index / 22
      const sway = Math.sin(u * 9 - time * 3) * Math.sin(u * Math.PI / 2) * 6
      const half = columnWidth * (0.78 + Math.sin(u * 16 - time * 4) * 0.15)
      left.push(`${n(x + sway - half)},${n(y + (tip - y) * u)}`)
      right.unshift(`${n(x + sway + half)},${n(y + (tip - y) * u)}`)
    }
    // 从右岸向下、左岸向上，保持与水池和圆形相同的绕向。
    path += `M${right.reverse().join('L')}L${left.reverse().join('L')}Z`
  }

  for (let index = 0; index < 3; index++) {
    const age = (p - index * 0.055) / 0.24
    if (age > 0 && age < 1) path += drop(x + Math.sin(index * 3 + time) * 12, y + (bottom - y) * age * age, 2.5 + index)
  }

  if (p >= LIQUID_IMPACT) {
    const fill = smooth((p - LIQUID_IMPACT) / (1 - LIQUID_IMPACT))
    const level = height + 8 - (height + 44) * fill
    const amplitude = Math.sin(Math.PI * clamp((p - LIQUID_IMPACT) / 0.74)) * Math.min(15, width * 0.025)
    const points: [number, number][] = []
    for (let index = 0; index <= 24; index++) {
      const px = -24 + (width + 48) * index / 24
      const distance = Math.abs(px - x)
      const ripple = Math.sin(distance * 0.045 - (p - LIQUID_IMPACT) * 45) * Math.exp(-distance / 170) * Math.exp(-(p - LIQUID_IMPACT) * 6) * 20
      points.push([px, level + Math.sin(index * 0.58 + time * 2.5) * amplitude + Math.sin(index * 1.1 - time * 2) * amplitude * 0.25 + ripple])
    }
    path += `M${n(points[0]![0])},${n(points[0]![1])}`
    for (let index = 1; index < points.length; index++) {
      const previous = points[index - 1]!
      const current = points[index]!
      const middle = (previous[0] + current[0]) / 2
      path += `C${n(middle)},${n(previous[1])} ${n(middle)},${n(current[1])} ${n(current[0])},${n(current[1])}`
    }
    path += `L${width + 24},${bottom}L-24,${bottom}Z`

    const age = (p - LIQUID_IMPACT) * 1.9
    for (let index = 0; index < 10; index++) {
      const life = age - (index % 3) * 0.018
      if (life <= 0 || life >= 0.48) continue
      const direction = index % 2 ? 1 : -1
      const px = x + direction * life * (75 + index * 22)
      const py = height - life * (110 + index * 9) + 430 * life * life
      path += drop(px, py, (2 + index % 3) * (1 - life / 0.55))
    }
  }
  return path
}
