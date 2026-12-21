package main

// uBlockDNS provides DNS-over-TLS with DNS-over-HTTPS fallback. Endpoint
// bootstrap uses the separately configured WARP bootstrap resolvers; user
// lookups never fall back to those resolvers.
import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"

)

const (
	ublockDoTHost = "rpslmg3c.dot.ublockdns.com"
	ublockDoTPort = "853"
	ublockDoHURL  = "https://my.ublockdns.com/rpslmg3c"
	ublockDoHHost = "my.ublockdns.com"
)

type warpContextDialer interface {
	DialContext(context.Context, string, string) (net.Conn, error)
}

type userDNS struct {
	tnet warpContextDialer
	bootstrap []netip.Addr
}

func (d *userDNS) lookup(ctx context.Context, name string) ([]netip.Addr, error) {
	return resolveWithProtocols(ctx, name,
		func(c context.Context, n string) ([]netip.Addr,error) { return d.lookupDoT(c,n) },
		func(c context.Context, n string) ([]netip.Addr,error) { return d.lookupDoH(c,n) })
}

// resolveWithProtocols makes the protocol order explicit and deliberately has
// no third/general-resolver callback: DoT failure permits only the DoH fallback.
func resolveWithProtocols(ctx context.Context, name string,
	dot func(context.Context,string)([]netip.Addr,error),
	doh func(context.Context,string)([]netip.Addr,error)) ([]netip.Addr,error) {
	ips, err := dot(ctx,name)
	if err == nil && len(ips)>0 {
		log("uBlockDNS DoT answered " + name + ": " + addrStrings(ips))
		return ips,nil
	}
	dotErr:=err
	if dotErr==nil { dotErr=errors.New("DoT returned no A/AAAA addresses") }
	log("uBlockDNS DoT failed for " + name + ": " + short(dotErr) + "; trying DoH")
	ips,dohErr:=doh(ctx,name)
	if dohErr==nil && len(ips)>0 {
		log("uBlockDNS DoH answered " + name + ": " + addrStrings(ips))
		return ips,nil
	}
	if dohErr==nil { dohErr=errors.New("DoH returned no A/AAAA addresses") }
	log("uBlockDNS DoT and DoH failed for " + name + ": DoT: " + short(dotErr) + "; DoH: " + short(dohErr))
	return nil,fmt.Errorf("uBlockDNS lookup failed (DoT: %v; DoH: %v)",dotErr,dohErr)
}

func addrStrings(ips []netip.Addr) string {
	out := make([]string, 0, len(ips))
	for _, ip := range ips { out = append(out, ip.String()) }
	return strings.Join(out, " ")
}

// endpointIPs uses only bootstrap resolvers and always sends their packets via tnet.
func (d *userDNS) endpointIPs(ctx context.Context, host string) ([]netip.Addr, error) {
	ips, err := lookupWithDNSServers(ctx, host, d.bootstrap, 5*time.Second, 2*time.Second,
		func(qctx context.Context, name string, server netip.Addr) ([]netip.Addr, error) {
			r := &net.Resolver{PreferGo:true, Dial:func(c context.Context, network, _ string) (net.Conn,error) {
				return d.tnet.DialContext(c, network, net.JoinHostPort(server.String(), "53"))
			}}
			return r.LookupNetIP(qctx, "ip", name)
		})
	if err != nil { return nil,err }
	if err=validatePublicAnswers(ips); err != nil { return nil,fmt.Errorf("unsafe uBlockDNS endpoint bootstrap answers: %w",err) }
	return ips,nil
}

func (d *userDNS) lookupDoT(ctx context.Context, name string) ([]netip.Addr, error) {
	servers, err := d.endpointIPs(ctx, ublockDoTHost)
	if err != nil { return nil, fmt.Errorf("bootstrap %s: %w", ublockDoTHost, err) }
	var failures []string
	for _, server := range servers {
		conn, dialErr := d.tnet.DialContext(ctx, "tcp", net.JoinHostPort(server.String(), ublockDoTPort))
		if dialErr != nil { failures = append(failures, server.String()+": "+short(dialErr)); continue }
		tlsConn := tls.Client(conn, &tls.Config{ServerName:ublockDoTHost, MinVersion:tls.VersionTLS12})
		if err = tlsConn.HandshakeContext(ctx); err != nil {
			conn.Close(); failures = append(failures, server.String()+" TLS: "+short(err)); continue
		}
		ips, queryErr := queryDNSStream(ctx, tlsConn, name)
		tlsConn.Close()
		if queryErr == nil && len(ips) > 0 { return ips, nil }
		if queryErr == nil { queryErr = errors.New("no A/AAAA records") }
		failures = append(failures, server.String()+": "+short(queryErr))
	}
	return nil, fmt.Errorf("DoT %s:853 failed: %s", ublockDoTHost, strings.Join(failures, "; "))
}

func (d *userDNS) lookupDoH(ctx context.Context, name string) ([]netip.Addr, error) {
	servers, err := d.endpointIPs(ctx, ublockDoHHost)
	if err != nil { return nil, fmt.Errorf("bootstrap %s: %w", ublockDoHHost, err) }
	var failures []string
	for _, server := range servers {
		transport := &http.Transport{DisableKeepAlives:true, TLSClientConfig:&tls.Config{ServerName:ublockDoHHost, MinVersion:tls.VersionTLS12},
			DialContext:func(c context.Context, network, address string) (net.Conn,error) {
				host, port, splitErr := net.SplitHostPort(address)
				if splitErr != nil || host != ublockDoHHost || port != "443" { return nil, errors.New("unexpected DoH dial target") }
				return d.tnet.DialContext(c, network, net.JoinHostPort(server.String(), "443"))
			}}
		client := &http.Client{Transport:transport, Timeout:8*time.Second,
			CheckRedirect:func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
		var combined []netip.Addr
		for _, qtype := range []uint16{1, 28} {
			packet, idErr := makeDNSQuery(name, qtype)
			if idErr != nil { transport.CloseIdleConnections(); return nil, idErr }
			req, reqErr := http.NewRequestWithContext(ctx, http.MethodPost, ublockDoHURL, bytes.NewReader(packet))
			if reqErr != nil { transport.CloseIdleConnections(); return nil, reqErr }
			req.Header.Set("Content-Type", "application/dns-message")
			req.Header.Set("Accept", "application/dns-message")
			resp, doErr := client.Do(req)
			if doErr != nil { failures = append(failures, server.String()+": "+short(doErr)); break }
			body, readErr := io.ReadAll(io.LimitReader(resp.Body, 65537))
			resp.Body.Close()
			if resp.StatusCode != http.StatusOK || !strings.HasPrefix(strings.ToLower(resp.Header.Get("Content-Type")), "application/dns-message") || readErr != nil || len(body) > 65536 {
				failures = append(failures, server.String()+": DoH HTTP "+resp.Status+" "+fmt.Sprint(readErr)); break
			}
			ips, parseErr := parseDNSResponseForName(body, binary.BigEndian.Uint16(packet[:2]), qtype, name)
			if parseErr != nil { failures = append(failures, server.String()+": "+short(parseErr)); break }
			combined = append(combined, ips...)
		}
		transport.CloseIdleConnections()
		if len(combined) == 0 && len(failures) == 0 { failures = append(failures, server.String()+": no A/AAAA records") }
		if len(combined) > 0 {
			if err := validatePublicAnswers(combined); err != nil { return nil, err }
			return combined, nil
		}
	}
	return nil, fmt.Errorf("DoH %s failed: %s", ublockDoHURL, strings.Join(failures, "; "))
}

func makeDNSQuery(name string, qtype uint16) ([]byte,error) {
	name = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(name)), ".")
	if name == "" || len(name) > 253 { return nil, errors.New("invalid DNS query name") }
	var b bytes.Buffer
	var id [2]byte
	if _,err:=rand.Read(id[:]); err!=nil { return nil,err }
	b.Write(id[:]); b.Write([]byte{1,0,0,1,0,0,0,0,0,0})
	for _, label := range strings.Split(name,".") {
		if len(label)==0 || len(label)>63 { return nil,errors.New("invalid DNS label") }
		b.WriteByte(byte(len(label))); b.WriteString(label)
	}
	b.WriteByte(0); binary.Write(&b,binary.BigEndian,qtype); binary.Write(&b,binary.BigEndian,uint16(1))
	return b.Bytes(),nil
}

func queryDNSStream(ctx context.Context, conn net.Conn, name string) ([]netip.Addr,error) {
	var all []netip.Addr
	for _, qtype := range []uint16{1,28} {
		packet,err:=makeDNSQuery(name,qtype); if err!=nil{return nil,err}
		if deadline,ok:=ctx.Deadline(); ok { conn.SetDeadline(deadline) }
		var size [2]byte; binary.BigEndian.PutUint16(size[:],uint16(len(packet)))
		if err=writeDNSAll(conn,append(size[:],packet...)); err!=nil{return nil,err}
		if _,err=io.ReadFull(conn,size[:]); err!=nil{return nil,err}
		n:=int(binary.BigEndian.Uint16(size[:])); if n<12 || n>65535{return nil,errors.New("invalid DoT DNS frame length")}
		response:=make([]byte,n); if _,err=io.ReadFull(conn,response); err!=nil{return nil,err}
		ips,err:=parseDNSResponseForName(response,binary.BigEndian.Uint16(packet[:2]),qtype,name)
		if err!=nil{return nil,err}; all=append(all,ips...)
	}
	if err:=validatePublicAnswers(all); err!=nil{return nil,err}
	return all,nil
}

func parseDNSResponse(msg []byte, id, qtype uint16) ([]netip.Addr,error) {
	return parseDNSResponseForName(msg,id,qtype,"")
}

func parseDNSResponseForName(msg []byte, id, qtype uint16, expectedName string) ([]netip.Addr,error) {
	if len(msg)<12 || binary.BigEndian.Uint16(msg[:2])!=id { return nil,errors.New("invalid DNS response ID/header") }
	flags:=binary.BigEndian.Uint16(msg[2:4])
	if flags&0x8000==0 || flags&0x0200!=0 { return nil,errors.New("DNS response is not authoritative wire response or was truncated") }
	if flags&0x000f!=0 { return nil,fmt.Errorf("DNS response RCODE %d",flags&0x000f) }
	qd:=int(binary.BigEndian.Uint16(msg[4:6])); an:=int(binary.BigEndian.Uint16(msg[6:8]))
	if qd!=1 || an>512 { return nil,errors.New("unexpected DNS question/answer count") }
	off:=12
	question,next,err:=readDNSName(msg,off); if err!=nil{return nil,err}; off=next
	if off+4>len(msg) || binary.BigEndian.Uint16(msg[off:off+2])!=qtype || binary.BigEndian.Uint16(msg[off+2:off+4])!=1 || (expectedName!="" && !strings.EqualFold(question,strings.TrimSuffix(expectedName,"."))) { return nil,errors.New("DNS question mismatch") }
	off+=4
	// Skip authority/additional records only after parsing every answer RR.
	var out []netip.Addr
	for i:=0;i<an;i++ {
		_,next,e:=readDNSName(msg,off); if e!=nil{return nil,e}; off=next
		if off+10>len(msg){return nil,errors.New("truncated DNS RR")}
		typ:=binary.BigEndian.Uint16(msg[off:off+2]); class:=binary.BigEndian.Uint16(msg[off+2:off+4]); rdlen:=int(binary.BigEndian.Uint16(msg[off+8:off+10])); off+=10
		if rdlen<0 || off+rdlen>len(msg){return nil,errors.New("truncated DNS RDATA")}
		if class==1 && typ==qtype {
			if typ==1 && rdlen==4 { var a [4]byte; copy(a[:],msg[off:off+4]); out=append(out,netip.AddrFrom4(a)) }
			if typ==28 && rdlen==16 { var a [16]byte; copy(a[:],msg[off:off+16]); out=append(out,netip.AddrFrom16(a)) }
		}
		off+=rdlen
	}
	if len(out)>0 { if err:=validatePublicAnswers(out); err!=nil{return nil,err} }
	return out,nil
}

func readDNSName(msg []byte, start int) (string,int,error) {
	if start<0 || start>=len(msg) { return "",0,errors.New("invalid DNS name offset") }
	var labels []string; pos:=start; next:=-1; hops:=0
	for {
		if pos>=len(msg) || hops>128 { return "",0,errors.New("malformed/compressed DNS name") }
		n:=int(msg[pos])
		if n&0xc0==0xc0 {
			if pos+1>=len(msg){return "",0,errors.New("truncated DNS compression pointer")}
			ptr:=((n&0x3f)<<8)|int(msg[pos+1]); if ptr>=len(msg){return "",0,errors.New("DNS compression pointer out of bounds")}
			if next<0 {next=pos+2}; pos=ptr; hops++; continue
		}
		if n&0xc0!=0 || n>63 {return "",0,errors.New("invalid DNS label length")}
		pos++
		if n==0 { if next<0 {next=pos}; break }
		if pos+n>len(msg){return "",0,errors.New("truncated DNS label")}
		labels=append(labels,string(msg[pos:pos+n])); pos+=n; hops++
	}
	return strings.Join(labels,"."),next,nil
}

func writeDNSAll(w io.Writer, b []byte) error {
	for len(b)>0 {
		n,err:=w.Write(b)
		if err!=nil{return err}
		if n<=0{return io.ErrShortWrite}
		b=b[n:]
	}
	return nil
}
