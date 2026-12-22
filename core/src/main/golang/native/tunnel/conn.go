package tunnel

import (
	"fmt"
	"reflect"
	"sort"
	"strings"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

func CloseAllConnections() {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
}

func closeMatch(filter func(conn C.Connection) bool) {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		if filter(c) {
			_ = c.Close()
		}
		return true
	})
}

func closeConnByGroup(name string) {
	closeMatch(func(conn C.Connection) bool {
		for _, c := range conn.Chains() {
			if c == name {
				return true
			}
		}

		return false
	})
}


// QueryConnections 连接快照（学 FlClash 实时连接视图）。
// mihomo 的 Tracker 接口只有 ID/Close/Info/Chains，连接详情在 Info() 返回的
// TrackerInfo 字段里（Metadata/UploadTotal/DownloadTotal/Rule/RulePayload），
// 不是同名方法——按方法反射取会全空。字段仍用反射提取，核心改字段也不崩。
func infoField(info any, name string) (reflect.Value, bool) {
	if info == nil {
		return reflect.Value{}, false
	}
	rv := reflect.ValueOf(info)
	if rv.Kind() == reflect.Pointer {
		if rv.IsNil() {
			return reflect.Value{}, false
		}
		rv = rv.Elem()
	}
	if rv.Kind() != reflect.Struct {
		return reflect.Value{}, false
	}
	f := rv.FieldByName(name)
	return f, f.IsValid()
}

func atomicField(info any, name string) int64 {
	f, ok := infoField(info, name)
	if !ok {
		return 0
	}
	// atomic.Int64 字段：取地址调 Load()；老版本 *atomic.Int64 同理
	v := f
	if v.Kind() != reflect.Pointer && v.CanAddr() {
		v = v.Addr()
	}
	if m := v.MethodByName("Load"); m.IsValid() && m.Type().NumIn() == 0 && m.Type().NumOut() == 1 {
		return asInt64(m.Call(nil)[0].Interface())
	}
	return asInt64(f.Interface())
}

func stringField(info any, name string) string {
	f, ok := infoField(info, name)
	if !ok {
		return ""
	}
	if s := fmt.Sprint(f.Interface()); s != "<nil>" {
		return s
	}
	return ""
}

func asInt64(v any) int64 {
	rv := reflect.ValueOf(v)
	switch rv.Kind() {
	case reflect.Int, reflect.Int8, reflect.Int16, reflect.Int32, reflect.Int64:
		return rv.Int()
	case reflect.Uint, reflect.Uint8, reflect.Uint16, reflect.Uint32, reflect.Uint64:
		return int64(rv.Uint())
	case reflect.Float32, reflect.Float64:
		return int64(rv.Float())
	}
	return 0
}

func metaField(meta any, names ...string) string {
	if meta == nil {
		return ""
	}
	rv := reflect.ValueOf(meta)
	if rv.Kind() == reflect.Pointer {
		if rv.IsNil() {
			return ""
		}
		rv = rv.Elem()
	}
	if rv.Kind() != reflect.Struct {
		return ""
	}
	for _, n := range names {
		if f := rv.FieldByName(n); f.IsValid() {
			if s := fmt.Sprint(f.Interface()); s != "" && s != "<nil>" && s != "invalid IP" {
				return s
			}
		}
	}
	return ""
}

func QueryConnections() (out []map[string]any) {
	out = make([]map[string]any, 0, 64)
	defer func() { _ = recover() }() // 快照失败只回空，不拖垮隧道
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		if len(out) >= 300 {
			return false
		}
		info := c.Info()
		var meta any
		if f, ok := infoField(info, "Metadata"); ok {
			meta = f.Interface()
		}
		chains := make([]string, 0, 4)
		for _, name := range c.Chains() {
			chains = append(chains, name)
		}
		host := metaField(meta, "Host")
		dst := metaField(meta, "DstIP", "DstIp")
		port := metaField(meta, "DstPort")
		target := host
		if target == "" {
			target = dst
		}
		if target != "" && port != "" && port != "0" {
			target += ":" + port
		}
		out = append(out, map[string]any{
			"target":   target,
			"process":  metaField(meta, "Process", "ProcessPath"),
			"network":  metaField(meta, "Network", "Type"),
			"upload":   atomicField(info, "UploadTotal"),
			"download": atomicField(info, "DownloadTotal"),
			"rule":     strings.TrimSpace(stringField(info, "Rule") + " " + stringField(info, "RulePayload")),
			"chains":   chains,
		})
		return true
	})
	sort.Slice(out, func(i, j int) bool {
		return out[i]["download"].(int64)+out[i]["upload"].(int64) >
			out[j]["download"].(int64)+out[j]["upload"].(int64)
	})
	if len(out) > 100 {
		out = out[:100]
	}
	return out
}
