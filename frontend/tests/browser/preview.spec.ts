import { expect, test } from '@playwright/test'

test('真实前端预览在服务未就绪时仍可浏览，桌面与手机布局可见', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '今天，有什么想聊的？' })).toBeVisible()
  // 不模拟业务数据，不触发生成或任何写入。仅等待初始列表读取结束。
  await expect(page.locator('.list-skeleton')).toHaveCount(0, { timeout: 15_000 })
  await page.screenshot({ path: 'artifacts/preview-desktop.png', fullPage: true, animations: 'disabled' })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: 'artifacts/preview-mobile.png', fullPage: true, animations: 'disabled' })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.getByRole('button', { name: '打开导航' }).click()
  await page.getByRole('button', { name: '关于你的记忆', exact: true }).click()
  await expect(page.getByRole('heading', { name: '让重要的事，被记住。' })).toBeVisible()
  expect(errors).toEqual([])
})
