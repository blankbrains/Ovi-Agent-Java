import { defineConfig } from 'vitest/config'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'

// Windows 上 C:\WINDOWS\TEMP 常不可写，vitest 在 tmpdir 下建临时目录会失败。
// 统一改用项目内的可写目录，避免每次运行都要手动设 TMPDIR/TEMP/TMP。
const tmp = join(process.cwd(), '.tmpdir')
mkdirSync(tmp, { recursive: true })
process.env.TMPDIR = tmp
process.env.TEMP = tmp
process.env.TMP = tmp

export default defineConfig({ test: { environment: 'node' } })
