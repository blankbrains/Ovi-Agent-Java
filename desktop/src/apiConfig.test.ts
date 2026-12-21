import { describe, expect, it } from 'vitest'
import { artifactContentUrl, computerScreenshotUrl, httpBaseUrl } from './apiConfig'

describe('HTTP endpoint configuration', () => {
  it('derives HTTP and HTTPS origins from RPC URLs', () => {
    expect(httpBaseUrl('ws://127.0.0.1:8765/rpc')).toBe('http://127.0.0.1:8765')
    expect(httpBaseUrl('wss://agent.example.test/base/rpc')).toBe('https://agent.example.test/base')
  })
  it('builds encoded artifact and screenshot URLs on the derived origin', () => {
    expect(artifactContentUrl('abc123')).toBe('http://127.0.0.1:8765/artifacts/abc123/content')
    expect(computerScreenshotUrl('shot-1')).toBe('http://127.0.0.1:8765/computer/screenshots/shot-1.png')
  })
})
