package main

import (
	"golang.org/x/sys/windows"
	"sort"
	"unsafe"
)

type candidate struct {
	address string
	kind    uint32
	gateway bool
}

func (c candidate) priority() int {
	n := 0
	if !c.gateway {
		n = 4
	}
	switch c.kind {
	case windows.IF_TYPE_IEEE80211:
		return n
	case windows.IF_TYPE_ETHERNET_CSMACD:
		return n + 1
	default:
		return n + 2
	}
}

func rankIPs(in []candidate) []string {
	sort.SliceStable(in, func(i, j int) bool { return in[i].priority() < in[j].priority() })
	out := []string{}
	seen := map[string]bool{}
	for _, c := range in {
		if !seen[c.address] {
			seen[c.address] = true
			out = append(out, c.address)
		}
	}
	return out
}

// Prefer a connected home adapter over the first virtual adapter in enumeration order.
func ips() []string {
	size := uint32(16 << 10)
	for attempts := 0; attempts < 3 && size <= 1<<22; attempts++ {
		buf := make([]byte, size)
		first := (*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0]))
		err := windows.GetAdaptersAddresses(windows.AF_INET, windows.GAA_FLAG_INCLUDE_GATEWAYS, 0, first, &size)
		if err == windows.ERROR_BUFFER_OVERFLOW {
			continue
		}
		if err != nil {
			break
		}
		var list []candidate
		for a := first; a != nil; a = a.Next {
			if a.OperStatus != windows.IfOperStatusUp {
				continue
			}
			for u := a.FirstUnicastAddress; u != nil; u = u.Next {
				ip := u.Address.IP().To4()
				if ip.IsPrivate() {
					list = append(list, candidate{ip.String(), a.IfType, a.FirstGatewayAddress != nil})
				}
			}
		}
		return rankIPs(list)
	}
	return fallbackIPs()
}
