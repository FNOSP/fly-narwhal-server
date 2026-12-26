/**
 * GitHub 下载代理配置（与桌面端设置页保持一致）。
 *
 * 预设列表按偏好排序，均为手动探测仓库 Release 资产后可直连返回的纯前缀
 * 代理（链接形如 `<代理>/https://github.com/...`）。用户可在下拉框中改选
 * 任意预设，或选「自定义」填入自己的 HTTPS 代理地址，或选「不使用代理」
 * 直连 GitHub。空串表示不走代理，选择结果保存在 localStorage，刷新后保持。
 */
export const PROXY_STORAGE_KEY = 'fwn:download:proxy'

export const PRESET_PROXIES = [
    'https://gh-proxy.com/',
    'https://gh-proxy.org/',
    'https://xsadwsd.kdns.fr/',
    'https://github.ednovas.xyz/',
    'https://fastgit.cc/',
]

export const DEFAULT_PROXY = PRESET_PROXIES[0]

/** 不走代理（直连 GitHub）的哨兵值。 */
export const DIRECT_PROXY = ''

/**
 * 已失效的旧代理 → 替换成的默认预设。`ghfast.top` 是上一版默认代理，
 * 2026-12 起下线；老访客的 localStorage 里可能还存着它，读到即迁移。
 */
export const RETIRED_PROXIES = {
    'https://ghfast.top/': DEFAULT_PROXY,
}

/** 若值是失效代理则返回替换值，否则原样返回。 */
export function migrateRetiredProxy(value) {
    return RETIRED_PROXIES[value] ?? value
}

const URL_PATTERN = /^https?:\/\/[^\s/?#]+[^\s]*$/i

/** 是否处于「不使用代理」的直连状态。 */
export function isDirectProxy(value) {
    return value === DIRECT_PROXY
}

/**
 * 校验并规范化代理地址。仅接受 HTTPS、必须带主机名、不能带账号密码、
 * 端口、查询串或片段；路径只保留真正的前缀段，末尾统一补一个 `/`。
 * 非法时返回 null。
 */
export function normalizeProxyUrl(value) {
    const raw = String(value ?? '').trim()
    if (!raw || !URL_PATTERN.test(raw)) return null
    let url
    try {
        url = new URL(raw)
    } catch {
        return null
    }
    if (
        url.protocol !== 'https:' ||
        !url.hostname ||
        url.port !== '' ||
        url.username !== '' ||
        url.password !== '' ||
        url.search !== '' ||
        url.hash !== ''
    ) {
        return null
    }
    const path = url.pathname.replace(/\/+$/, '')
    return `${url.origin}${path}/`
}

/** 组装最终下载链接：只给 GitHub 链接拼代理前缀，其余（如 Releases 页）原样返回；不使用代理时直连。 */
export function proxiedUrl(proxy, officialUrl) {
    if (!officialUrl || !/^https:\/\/github\.com\//i.test(officialUrl)) {
        return officialUrl
    }
    if (isDirectProxy(proxy)) return officialUrl
    return `${proxy}${officialUrl}`
}
