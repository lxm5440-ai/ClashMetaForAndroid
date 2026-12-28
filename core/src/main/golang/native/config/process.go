package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"regexp"
	"strings"
	"time"

	"github.com/dlclark/regexp2"

	"cfa/native/common"

	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

var processors = []processor{
	patchOverride,
	patchExternalController, // after override: external controller is always forced empty (v2.11.48)
	patchGeneral,
	patchProfile,
	patchDns,
	patchTun,
	patchListeners,
	patchProviders,
	patchAutoSelectOnlyRegions,
	patchCustomRules,
	validConfig,
}

type processor func(cfg *config.RawConfig, profileDir string) error

func patchOverride(cfg *config.RawConfig, _ string) error {
	if err := json.NewDecoder(strings.NewReader(ReadOverride(OverrideSlotPersist))).Decode(cfg); err != nil {
		log.Warnln("Apply persist override: %s", err.Error())
	}
	if err := json.NewDecoder(strings.NewReader(ReadOverride(OverrideSlotSession))).Decode(cfg); err != nil {
		log.Warnln("Apply session override: %s", err.Error())
	}

	return nil
}

func patchExternalController(cfg *config.RawConfig, _ string) error {
	cfg.ExternalController = ""
	cfg.ExternalControllerTLS = ""

	return nil
}

func patchGeneral(cfg *config.RawConfig, profileDir string) error {
	// 必须开的写死开、入口隐藏 (v2.11.50): 测速统一口径 + 同时连多个节点
	cfg.UnifiedDelay = true
	cfg.TCPConcurrent = true
	cfg.Interface = ""
	cfg.RoutingMark = 0
	if cfg.ExternalController != "" || cfg.ExternalControllerTLS != "" {
		cfg.ExternalUI = profileDir + "/ui"
	}

	return nil
}

func patchProfile(cfg *config.RawConfig, _ string) error {
	cfg.Profile.StoreSelected = false
	cfg.Profile.StoreFakeIP = true

	return nil
}

func patchDns(cfg *config.RawConfig, _ string) error {
	if !cfg.DNS.Enable {
		cfg.DNS = config.DefaultRawConfig().DNS
		cfg.DNS.Enable = true
		cfg.DNS.NameServer = defaultNameServers
		cfg.DNS.EnhancedMode = C.DNSFakeIP
		cfg.DNS.FakeIPRange = defaultFakeIPRange
		cfg.DNS.FakeIPFilter = defaultFakeIPFilter

		cfg.ClashForAndroid.AppendSystemDNS = true
	}

	// FakeIP 增强必须开: 订阅 DNS 开着但模式不对也强制 FakeIP
	if cfg.DNS.EnhancedMode != C.DNSFakeIP {
		cfg.DNS.EnhancedMode = C.DNSFakeIP
		if cfg.DNS.FakeIPRange == "" {
			cfg.DNS.FakeIPRange = defaultFakeIPRange
		}
	}
	if cfg.ClashForAndroid.AppendSystemDNS {
		cfg.DNS.NameServer = append(cfg.DNS.NameServer, "system://")
	}

	return nil
}

func patchTun(cfg *config.RawConfig, _ string) error {
	cfg.Tun.Enable = false
	cfg.Tun.AutoRoute = false
	cfg.Tun.AutoDetectInterface = false
	return nil
}

func patchListeners(cfg *config.RawConfig, _ string) error {
	newListeners := make([]map[string]any, 0, len(cfg.Listeners))
	for _, mapping := range cfg.Listeners {
		if proxyType, existType := mapping["type"].(string); existType {
			switch proxyType {
			case "tproxy", "redir", "tun":
				continue // remove those listeners which is not supported
			}
		}
		newListeners = append(newListeners, mapping)
	}
	cfg.Listeners = newListeners
	return nil
}

func patchProviders(cfg *config.RawConfig, profileDir string) error {
	forEachProviders(cfg, func(index int, total int, key string, provider map[string]any, prefix string) {
		path, _ := provider["path"].(string)
		if len(path) > 0 {
			path = common.ResolveAsRoot(path)
		} else if url, ok := provider["url"].(string); ok {
			path = prefix + "/" + utils.MakeHash([]byte(url)).String() // same as C.GetPathByHash
		} else {
			return // both path and url are empty, maybe inline provider
		}
		provider["path"] = profileDir + "/providers/" + path
	})

	return nil
}

func validConfig(cfg *config.RawConfig, _ string) error {
	if len(cfg.Proxy) == 0 && len(cfg.ProxyProvider) == 0 {
		return errors.New("profile does not contain `proxies` or `proxy-providers`")
	}

	if _, err := regexp2.Compile(cfg.ClashForAndroid.UiSubtitlePattern, 0); err != nil {
		return fmt.Errorf("compile ui-subtitle-pattern: %s", err.Error())
	}

	return nil
}

// 自动优选：只许新加坡 / 日本 / 美国 / 台湾，其他地区连临时兜底都不行。
// 做法在加载配置时强制改写（订阅怎么更新都生效，override 也绕不过）：
//  1. 新建 url-test 组「自动优选·新日美台」，每 300 秒测一轮延迟，
//     选延迟最低的；当前节点失效或比最快慢 100ms 以上才自动切走。
//     自动组只纳入页脚确认地区正确的节点；未测节点作为候补，确认错误的节点跳过。
//  2. 订阅里写死的节点只保留新/日/美/台，其余节点直接删掉，
//     全局模式里也选不到其他地区；有新/日/美/台写死节点时连
//     proxy-providers 一起删，防止 provider 里混入其他地区。
//  3. 没有写死节点、只有 provider 时，用 filter 只收新/日/美/台，
//     并关掉 provider 自带测速（不去连其他地区节点测延迟）。
//  4. 最上面加 select 组「节点选择·新日美台（自动/手动）」：第一项是
//     自动优选组（默认选中），后面是全部新/日/美/台节点。用户点某个
//     节点即手动锁定，自动测速不会抢回；点回第一项即恢复自动。
//     手动选择只在本次运行有效，重启/重载配置后回到自动优选
//     （patchProfile 里 StoreSelected=false）。
//  5. 其他所有代理组一律改成只指向节点选择组（纯直连/拒绝组除外），
//     规则里直达某个其他地区节点的也改到节点选择组。
//  6. 自动优选组为空（新/日/美/台全没了）时 empty-fallback=REJECT，
//     宁可打不开，也绝不临时串到其他地区或悄悄直连。
const autoSelectGroupName = "自动优选·新日美台（点此恢复自动）"
const manualSelectGroupName = "节点选择·新日美台（自动/手动）"

var (
	autoSelectIncludePattern = `(?i)(新加坡|狮城|Singapore|🇸🇬|(^|[^A-Za-z])SG([^A-Za-z]|$)|日本|东京|大阪|Japan|Tokyo|Osaka|🇯🇵|(^|[^A-Za-z])JP([^A-Za-z]|$)|美国|洛杉矶|纽约|西雅图|硅谷|达拉斯|芝加哥|休斯顿|凤凰城|拉斯维加斯|波特兰|丹佛|迈阿密|亚特兰大|United States|America|🇺🇸|(^|[^A-Za-z])USA?([^A-Za-z]|$)|台湾|台灣|台北|臺北|新北|高雄|台中|臺中|台南|臺南|桃园|桃園|新竹|基隆|嘉义|嘉義|Taiwan|Taipei|Kaohsiung|Taichung|Tainan|🇹🇼|(^|[^A-Za-z])TW([^A-Za-z]|$))`
	autoSelectExcludePattern = `(?i)(剩余|流量|到期|过期|官网|订阅|套餐|重置|Traffic|Expire|香港|韩国|英国|德国|法国|荷兰|加拿大|澳大利亚|印度|泰国|越南|马来西亚|印度尼西亚|菲律宾|俄罗斯|土耳其|巴西|阿根廷|南美|Hong ?Kong|Korea|London|Frankfurt|Canada|Australia|South America)`
	autoSelectIncludeRegexp  = regexp.MustCompile(autoSelectIncludePattern)
	autoSelectExcludeRegexp  = regexp.MustCompile(autoSelectExcludePattern)
)

func isAutoSelectNode(name string) bool {
	return autoSelectIncludeRegexp.MatchString(name) &&
		!autoSelectExcludeRegexp.MatchString(name)
}

func autoSelectStringList(value any) []string {
	switch list := value.(type) {
	case []string:
		return list
	case []any:
		result := make([]string, 0, len(list))
		for _, item := range list {
			if text, ok := item.(string); ok {
				result = append(result, text)
			}
		}
		return result
	default:
		return nil
	}
}


// 自动优选只使用页脚确认地区正确的节点；未测节点候补，确认不符的节点不进入自动组。

var regionPatterns = map[string]*regexp.Regexp{
	"SG": regexp.MustCompile(`(?i)(新加坡|狮城|Singapore|🇸🇬|(^|[^A-Za-z])SG([^A-Za-z]|$))`),
	"JP": regexp.MustCompile(`(?i)(日本|东京|大阪|Japan|Tokyo|Osaka|🇯🇵|(^|[^A-Za-z])JP([^A-Za-z]|$))`),
	"US": regexp.MustCompile(`(?i)(美国|洛杉矶|纽约|西雅图|硅谷|达拉斯|芝加哥|休斯顿|凤凰城|拉斯维加斯|波特兰|丹佛|迈阿密|亚特兰大|United States|America|🇺🇸|(^|[^A-Za-z])USA?([^A-Za-z]|$))`),
	"TW": regexp.MustCompile(`(?i)(台湾|台灣|台北|臺北|新北|高雄|台中|臺中|台南|臺南|桃园|桃園|新竹|基隆|嘉义|嘉義|Taiwan|Taipei|Kaohsiung|Taichung|Tainan|🇹🇼|(^|[^A-Za-z])TW([^A-Za-z]|$))`),
}

func nodeRegion(name string) string {
	if autoSelectExcludeRegexp.MatchString(name) {
		return "" // 流量/到期信息节点、南美等不算四地
	}
	// 国旗最可信，先按国旗判，防「🇹🇼台湾 日本中转」被后面的词抢走
	for code, flag := range map[string]string{"SG": "🇸🇬", "JP": "🇯🇵", "US": "🇺🇸", "TW": "🇹🇼"} {
		if strings.Contains(name, flag) {
			return code
		}
	}
	for _, code := range []string{"SG", "JP", "US", "TW"} {
		if regionPatterns[code].MatchString(name) {
			return code
		}
	}
	return ""
}

// 地区范围（新加坡/日本/美国/台湾四个开关）：自动组只从开着的地区选。
func loadRegionScope() map[string]bool {
	scope := map[string]bool{"SG": true, "JP": true, "US": true, "TW": true}
	// v2.11.53 加台湾：新版写 region_scope_v2.txt（用户关台湾也尊重）；
	// 只有旧文件时自动补台湾，升级后第一次加载就生效，不等界面重写。
	data, err := os.ReadFile(C.Path.Resolve("region_scope_v2.txt"))
	legacy := false
	if err != nil {
		data, err = os.ReadFile(C.Path.Resolve("region_scope.txt"))
		legacy = true
	}
	if err != nil {
		return scope
	}
	picked := map[string]bool{}
	for _, part := range strings.Split(strings.TrimSpace(string(data)), ",") {
		part = strings.TrimSpace(part)
		if part == "SG" || part == "JP" || part == "US" || part == "TW" {
			picked[part] = true
		}
	}
	if len(picked) == 0 {
		return scope
	}
	if legacy {
		picked["TW"] = true
	}
	return picked
}

func scopeFilterPattern(scope map[string]bool) string {
	parts := make([]string, 0, 4)
	for _, code := range []string{"SG", "JP", "US", "TW"} {
		if scope[code] {
			parts = append(parts, regionPatterns[code].String())
		}
	}
	return "(" + strings.Join(parts, "|") + ")"
}

// 地区分层只看 Google 搜索页脚的 IP 推断位置：
// tier2 页脚地区与节点标称一致（2小时内）；tier1 未测/测不到/过期；
// tier0 页脚明确显示地区不符（2小时内），不进入自动优选组。
type nodeVerdict struct {
	Verdict string `json:"verdict"`
	Actual  string `json:"actual"`
	At      int64  `json:"at"`
	Google  string `json:"google"`
}

func loadVerdicts() map[string]nodeVerdict {
	out := map[string]nodeVerdict{}
	data, err := os.ReadFile(C.Path.Resolve("node_region_verdicts.json"))
	if err != nil {
		return out
	}
	_ = json.Unmarshal(data, &out)
	return out
}

func verdictTier(name string, verdicts map[string]nodeVerdict) int {
	v, ok := verdicts[name]
	if !ok || v.At == 0 {
		return 1
	}
	age := time.Since(time.UnixMilli(v.At))
	if v.Verdict == "REAL" && v.Google != "" &&
		v.Google == nodeRegion(name) && age < 2*time.Hour {
		return 2
	}
	if age < 2*time.Hour && v.Verdict == "FAKE" {
		return 0
	}
	return 1
}

func autoSelectExcludePatternWithVerdicts(verdicts map[string]nodeVerdict) string {
	rejected := make([]string, 0)
	for name := range verdicts {
		if name != "" && verdictTier(name, verdicts) == 0 {
			rejected = append(rejected, regexp.QuoteMeta(name))
		}
	}
	if len(rejected) == 0 {
		return autoSelectExcludePattern
	}
	return "(?i)(?:" + autoSelectExcludePattern + "|^(?:" + strings.Join(rejected, "|") + ")$)"
}

func patchAutoSelectOnlyRegions(cfg *config.RawConfig, _ string) error {
	matchedNames := make([]string, 0)
	keptProxies := make([]map[string]any, 0, len(cfg.Proxy))
	removedNames := make(map[string]bool)

	for _, proxy := range cfg.Proxy {
		name, _ := proxy["name"].(string)
		if name != "" && isAutoSelectNode(name) {
			// 去掉链式前置代理，防止借其他地区中转出去。
			delete(proxy, "dialer-proxy")
			delete(proxy, "dialer-proxy-group")
			matchedNames = append(matchedNames, name)
			keptProxies = append(keptProxies, proxy)
		} else if name != "" {
			removedNames[name] = true
		}
	}
	cfg.Proxy = keptProxies

	autoGroup := map[string]any{
		"name":            autoSelectGroupName,
		"type":            "url-test",
		"url":             "http://www.gstatic.com/generate_204",
		"interval":        300,
		"tolerance":       100, // 容差加大：延迟差<100ms不切换，防抖动频繁换节点断GPT流式长连接
		"timeout":         3000,
		"max-failed-times": 1,
		"lazy":            false,
		"empty-fallback":  "REJECT",
	}

	scope := loadRegionScope()
	if len(matchedNames) > 0 {
		scoped := make([]string, 0, len(matchedNames))
		for _, name := range matchedNames {
			if scope[nodeRegion(name)] {
				scoped = append(scoped, name)
			}
		}
		verdicts := loadVerdicts()
		tiers := map[int][]string{}
		for _, name := range scoped {
			t := verdictTier(name, verdicts)
			tiers[t] = append(tiers[t], name)
		}
		var autoNames []string
		tierUsed := -1
		if len(tiers[2]) >= 3 {
			// 验证通过够多才只在通过里选最快
			autoNames, tierUsed = tiers[2], 2
		} else if len(tiers[2]) > 0 {
			// 网速优先：通过的太少（可能只有慢节点）时把未测的也放进来比延迟，
			// 只排除已验证不通过的；巡检发现当前节点不通过会在空闲时重载换走。
			autoNames = append(append([]string{}, tiers[2]...), tiers[1]...)
			tierUsed = 2
		} else if len(tiers[1]) > 0 {
			autoNames, tierUsed = tiers[1], 1
		}
		if len(autoNames) > 0 {
			autoGroup["proxies"] = autoNames
		}
		log.Infoln("auto-select footer-verified tier=%d: %d nodes in auto group (scope %v, verified=%d untested=%d rejected=%d)",
			tierUsed, len(autoNames), scope, len(tiers[2]), len(tiers[1]), len(tiers[0]))
		// 已有写死的新/日/美/台节点：provider 里可能混着其他地区，
		// 直接删掉 provider，保证任何模式下都连不到其他地区。
		cfg.ProxyProvider = map[string]map[string]any{}
	} else {
		// 只有 provider 型订阅：按名字过滤，只收新/日/美/台。
		autoGroup["include-all-providers"] = true
		autoGroup["filter"] = scopeFilterPattern(scope)
		autoGroup["exclude-filter"] = autoSelectExcludePatternWithVerdicts(loadVerdicts())

		for _, provider := range cfg.ProxyProvider {
			// 关掉 provider 自带测速，不去连其他地区节点。
			if healthCheck, ok := provider["health-check"].(map[string]any); ok {
				healthCheck["enable"] = false
			}
			if override, ok := provider["override"].(map[string]any); ok {
				delete(override, "dialer-proxy")
				delete(override, "dialer-proxy-group")
			}
			if via, ok := provider["proxy"].(string); ok && removedNames[via] {
				provider["proxy"] = autoSelectGroupName
			}
		}
	}

	// 节点选择组：默认选自动优选（第一项），手动点节点即锁定手动，
	// 自动逻辑只在自动优选组内部测速切换，抢不回手动选择。
	selectGroup := map[string]any{
		"name":           manualSelectGroupName,
		"type":           "select",
		"empty-fallback": "REJECT",
	}
	if len(matchedNames) > 0 {
		members := make([]string, 0, len(matchedNames)+1)
		members = append(members, autoSelectGroupName)
		members = append(members, matchedNames...)
		selectGroup["proxies"] = members
	} else {
		selectGroup["proxies"] = []string{autoSelectGroupName}
		selectGroup["include-all-providers"] = true
		selectGroup["filter"] = autoSelectIncludePattern
		selectGroup["exclude-filter"] = autoSelectExcludePattern
	}

	builtinOnly := map[string]bool{
		"DIRECT": true, "REJECT": true, "REJECT-DROP": true,
		"PASS": true, "COMPATIBLE": true,
	}

	groups := make([]map[string]any, 0, len(cfg.ProxyGroup)+2)
	groups = append(groups, selectGroup, autoGroup)

	for _, group := range cfg.ProxyGroup {
		name, _ := group["name"].(string)
		if name == autoSelectGroupName || name == manualSelectGroupName ||
			name == "自动优选·新日美（点此恢复自动）" || name == "节点选择·新日美（自动/手动）" {
			continue
		}

		members := autoSelectStringList(group["proxies"])
		onlyBuiltin := len(members) > 0
		for _, member := range members {
			if !builtinOnly[member] {
				onlyBuiltin = false
				break
			}
		}
		_, hasUse := group["use"]
		if onlyBuiltin && !hasUse &&
			group["include-all"] != true &&
			group["include-all-proxies"] != true &&
			group["include-all-providers"] != true {
			groups = append(groups, group)
			continue
		}

		// 其余组全部只指向节点选择组，不留任何其他地区入口。
		group["type"] = "select"
		group["proxies"] = []string{manualSelectGroupName}
		group["empty-fallback"] = "REJECT"
		for _, key := range []string{
			"use", "include-all", "include-all-proxies",
			"include-all-providers", "filter", "exclude-filter",
			"exclude-type", "url", "interval", "tolerance",
			"timeout", "lazy", "max-failed-times",
		} {
			delete(group, key)
		}
		groups = append(groups, group)
	}
	cfg.ProxyGroup = groups

	// 规则里直达已删节点的，改到节点选择组。
	for i, rule := range cfg.Rule {
		parts := strings.Split(rule, ",")
		changed := false
		for j := 1; j < len(parts); j++ {
			if removedNames[strings.TrimSpace(parts[j])] {
				parts[j] = manualSelectGroupName
				changed = true
			}
		}
		if changed {
			cfg.Rule[i] = strings.Join(parts, ",")
		}
	}
	if len(cfg.Rule) == 0 {
		cfg.Rule = []string{"MATCH," + manualSelectGroupName}
	}
	// 地区识别探活域名强制走节点选择组，防止订阅规则把探活直连出去测错出口。
	probeRules := []string{
		"DOMAIN,ipinfo.io," + manualSelectGroupName,
		"DOMAIN,api.ip.sb," + manualSelectGroupName,
		// 谷歌/Gemini 全域名强制走节点组，规则模式也不能直连漏真实位置
		"DOMAIN-SUFFIX,google.com," + manualSelectGroupName,
		"DOMAIN-SUFFIX,gstatic.com," + manualSelectGroupName,
		"DOMAIN-SUFFIX,googleapis.com," + manualSelectGroupName,
		"DOMAIN-SUFFIX,googleusercontent.com," + manualSelectGroupName,
		// ChatGPT/OpenAI 全域名同谷歌强制走节点组，规则模式不直连（直连会卡/地区不支持）
		"DOMAIN-SUFFIX,chatgpt.com," + manualSelectGroupName,
		"DOMAIN-SUFFIX,openai.com," + manualSelectGroupName,
		"DOMAIN-SUFFIX,oaistatic.com," + manualSelectGroupName,
		"DOMAIN-SUFFIX,oaiusercontent.com," + manualSelectGroupName,
	}
	cfg.Rule = append(probeRules, cfg.Rule...)

	log.Infoln("auto-select only SG/JP/US/TW: %d explicit nodes, %d removed",
		len(matchedNames), len(removedNames))

	return nil
}

// 自定义规则开关/计数：配置解析失败时 load.go 关掉它重试，保证 Clash 能起来。
var customRulesDisabled bool
var customRulesApplied int

// 自定义规则（学 FlClash 覆写/自定义规则）：独立文件 custom_rules.txt，
// 订阅每日更新只覆盖 config.yaml，不覆盖此文件，故更新不丢。
// 安全边界：目标只许 DIRECT/REJECT/节点选择组，PROXY/GLOBAL/自动等别名
// 一律改到节点选择组，防借自定义规则绕到其他地区/假节点；探活域名不许改。
func patchCustomRules(cfg *config.RawConfig, _ string) error {
	customRulesApplied = 0
	if customRulesDisabled {
		return nil
	}
	data, err := os.ReadFile(C.Path.Resolve("custom_rules.txt"))
	if err != nil {
		return nil // 无文件=无自定义规则，正常
	}
	allowedTypes := map[string]bool{
		"DOMAIN": true, "DOMAIN-SUFFIX": true, "DOMAIN-KEYWORD": true,
		"DOMAIN-REGEX": true, "IP-CIDR": true, "IP-CIDR6": true,
		"GEOIP": true, "GEOSITE": true, "PROCESS-NAME": true,
		"PROCESS-PATH": true, "DST-PORT": true, "SRC-PORT": true,
		"NETWORK": true, "SRC-IP-CIDR": true,
	}
	probeDomains := map[string]bool{
		"ipinfo.io": true, "api.ip.sb": true, "gemini.google.com": true,
		"www.google.com": true, "www.gstatic.com": true,
	}
	seen := map[string]bool{}
	rules := make([]string, 0, 32)
	for _, line := range strings.Split(string(data), "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") || len(rules) >= 200 {
			continue
		}
		parts := strings.Split(line, ",")
		if len(parts) != 3 && !(len(parts) == 4 && strings.EqualFold(strings.TrimSpace(parts[3]), "no-resolve")) {
			continue // 形状不对直接丢，坏行绝不拖垮整份配置解析
		}
		for i := range parts {
			parts[i] = strings.TrimSpace(parts[i])
		}
		typ := strings.ToUpper(parts[0])
		if !allowedTypes[typ] {
			continue // MATCH/RULE-SET 等不收，防全劫持/引用不存在的 provider
		}
		if probeDomains[strings.ToLower(parts[1])] ||
			strings.HasSuffix(strings.ToLower(parts[1]), "google.com") ||
			strings.HasSuffix(strings.ToLower(parts[1]), "googleapis.com") ||
			strings.HasSuffix(strings.ToLower(parts[1]), "chatgpt.com") ||
			strings.HasSuffix(strings.ToLower(parts[1]), "openai.com") ||
			strings.HasSuffix(strings.ToLower(parts[1]), "oaistatic.com") ||
			strings.HasSuffix(strings.ToLower(parts[1]), "oaiusercontent.com") {
			continue
		}
		if !validCustomRulePayload(typ, parts[1]) {
			continue
		}
		// 目标在最后一段，或 no-resolve 前一段
		ti := len(parts) - 1
		if strings.EqualFold(parts[ti], "no-resolve") && ti > 2 {
			ti--
		}
		switch strings.ToUpper(parts[ti]) {
		case "DIRECT", "REJECT", "REJECT-DROP":
			parts[ti] = strings.ToUpper(parts[ti])
		case "PROXY", "GLOBAL", "自动", "自动优选", "节点选择",
			"节点选择·新日美（自动/手动）", "自动优选·新日美（点此恢复自动）":
			parts[ti] = manualSelectGroupName
		default:
			if parts[ti] != manualSelectGroupName {
				continue // 其他目标一律丢弃，防绕地区限制
			}
		}
		parts[0] = typ
		rule := strings.Join(parts, ",")
		if seen[rule] {
			continue
		}
		seen[rule] = true
		rules = append(rules, rule)
	}
	if len(rules) > 0 {
		// 探活规则已在 cfg.Rule 头部，自定义规则插到探活之后、订阅规则之前；
		// 探活条数动态数（ipinfo/ip.sb/gemini/www.google.com），防改探活后错位
		head := 0
		for head < len(cfg.Rule) &&
			(strings.HasPrefix(cfg.Rule[head], "DOMAIN,") || strings.HasPrefix(cfg.Rule[head], "DOMAIN-SUFFIX,")) &&
			(probeDomains[strings.ToLower(strings.Split(cfg.Rule[head], ",")[1])] ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "google.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "gstatic.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "googleapis.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "googleusercontent.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "chatgpt.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "openai.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "oaistatic.com") ||
				strings.HasSuffix(strings.ToLower(strings.Split(cfg.Rule[head], ",")[1]), "oaiusercontent.com")) {
			head++
		}
		merged := make([]string, 0, len(cfg.Rule)+len(rules))
		merged = append(merged, cfg.Rule[:head]...)
		merged = append(merged, rules...)
		merged = append(merged, cfg.Rule[head:]...)
		cfg.Rule = merged
		customRulesApplied = len(rules)
		log.Infoln("custom rules applied: %d", len(rules))
	}
	return nil
}

// validCustomRulePayload 载荷严格校验：一条写错只丢这一条，
// 不让 mihomo 整份配置 ParseRawConfig 失败导致 Clash 起不来/协议连不上。
func validCustomRulePayload(typ, v string) bool {
	if v == "" || strings.ContainsAny(v, " \t") {
		return false
	}
	switch typ {
	case "DOMAIN", "DOMAIN-SUFFIX":
		return regexp.MustCompile(`^[a-zA-Z0-9_*-]+(\.[a-zA-Z0-9_-]+)+$`).MatchString(v)
	case "DOMAIN-KEYWORD", "PROCESS-NAME", "PROCESS-PATH":
		return len(v) <= 128
	case "DOMAIN-REGEX":
		_, err := regexp.Compile(v)
		return err == nil
	case "IP-CIDR", "SRC-IP-CIDR":
		ip, _, err := net.ParseCIDR(v)
		return err == nil && ip.To4() != nil
	case "IP-CIDR6":
		ip, _, err := net.ParseCIDR(v)
		return err == nil && ip.To4() == nil
	case "GEOIP":
		return regexp.MustCompile(`^([a-zA-Z]{2}|LAN|lan)$`).MatchString(v)
	case "GEOSITE":
		return regexp.MustCompile(`^[a-zA-Z0-9_-]+$`).MatchString(v)
	case "DST-PORT", "SRC-PORT":
		return regexp.MustCompile(`^([0-9]{1,5})(-([0-9]{1,5}))?$`).MatchString(v)
	case "NETWORK":
		return strings.EqualFold(v, "tcp") || strings.EqualFold(v, "udp")
	}
	return false
}

func process(cfg *config.RawConfig, profileDir string) error {
	for _, p := range processors {
		if err := p(cfg, profileDir); err != nil {
			return err
		}
	}

	return nil
}
