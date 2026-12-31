package main

import (
	"fmt"
	"github.com/grandcat/zeroconf"
	"net"
)

// Advertise the listener only on the selected LAN. The secret stays in the QR.
func advertise(ip net.IP, port int) (*zeroconf.Server, error) {
	interfaces, err := net.Interfaces()
	if err != nil {
		return nil, err
	}
	for _, iface := range interfaces {
		addrs, _ := iface.Addrs()
		for _, addr := range addrs {
			a, _, _ := net.ParseCIDR(addr.String())
			if a.Equal(ip) {
				name := fmt.Sprintf("Tracker-%d", port)
				return zeroconf.RegisterProxy(name, "_tracker._tcp", "local", port, name, []string{ip.String()}, []string{"v=1"}, []net.Interface{iface})
			}
		}
	}
	return nil, fmt.Errorf("network interface for %s disappeared", ip)
}
