package main

import (
	"context"
	"encoding/binary"
	"errors"
	"net/netip"
	"strings"
	"testing"
)

func dnsAnswerPacket(t *testing.T, qtype uint16, address string) ([]byte,uint16) {
	t.Helper()
	q,err:=makeDNSQuery("example.com",qtype); if err!=nil{t.Fatal(err)}
	id:=binary.BigEndian.Uint16(q[:2])
	out:=append([]byte(nil),q...)
	binary.BigEndian.PutUint16(out[2:4],0x8180)
	binary.BigEndian.PutUint16(out[6:8],1)
	out=append(out,0xc0,0x0c)
	out=binary.BigEndian.AppendUint16(out,qtype)
	out=binary.BigEndian.AppendUint16(out,1)
	out=binary.BigEndian.AppendUint32(out,60)
	ip:=netip.MustParseAddr(address)
	raw:=ip.AsSlice()
	out=binary.BigEndian.AppendUint16(out,uint16(len(raw)))
	out=append(out,raw...)
	return out,id
}

func TestUBlockDNSQueryWireAndResponseParsing(t *testing.T) {
	q,err:=makeDNSQuery("Example.COM.",1)
	if err!=nil{t.Fatal(err)}
	if binary.BigEndian.Uint16(q[4:6])!=1{t.Fatal("query must contain one question")}
	response,id:=dnsAnswerPacket(t,1,"8.8.8.8")
	got,err:=parseDNSResponse(response,id,1)
	if err!=nil{t.Fatal(err)}
	if len(got)!=1 || got[0].String()!="8.8.8.8"{t.Fatalf("unexpected DNS answer: %v",got)}
	if _,err=parseDNSResponseForName(response,id,1,"attacker.example"); err==nil { t.Fatal("mismatched DNS question name accepted") }
}

func TestUBlockDNSRejectsMixedOrPrivateDNSAnswer(t *testing.T) {
	response,id:=dnsAnswerPacket(t,1,"192.168.1.9")
	if _,err:=parseDNSResponse(response,id,1);err==nil{t.Fatal("private DNS answer accepted")}
	response,id=dnsAnswerPacket(t,1,"8.8.8.8")
	response[0]^=0xff
	if _,err:=parseDNSResponse(response,id,1);err==nil{t.Fatal("mismatched DNS transaction ID accepted")}
}

func TestUBlockDNSRejectsMalformedCompressionPointer(t *testing.T) {
	if _,_,err:=readDNSName([]byte{0xc0,0xff},0);err==nil{t.Fatal("out-of-range DNS pointer accepted")}
	if _,_,err:=readDNSName([]byte{0xc0,0x00},0);err==nil{t.Fatal("self-referential DNS pointer accepted")}
}

func TestUBlockDNSUsesDoHOnlyAfterDoTFailure(t *testing.T) {
	calls:=[]string{}
	got,err:=resolveWithProtocols(context.Background(),"example.com",
		func(context.Context,string)([]netip.Addr,error){calls=append(calls,"DoT");return nil,errors.New("port blocked")},
		func(context.Context,string)([]netip.Addr,error){calls=append(calls,"DoH");return []netip.Addr{netip.MustParseAddr("8.8.8.8")},nil})
	if err!=nil{t.Fatal(err)}
	if strings.Join(calls,",")!="DoT,DoH"{t.Fatalf("wrong protocol order: %v",calls)}
	if len(got)!=1 || got[0].String()!="8.8.8.8"{t.Fatalf("unexpected answer: %v",got)}
}

func TestUBlockDNSFailsClosedWhenBothProtocolsFail(t *testing.T) {
	calls:=0
	_,err:=resolveWithProtocols(context.Background(),"example.com",
		func(context.Context,string)([]netip.Addr,error){calls++;return nil,errors.New("DoT unavailable")},
		func(context.Context,string)([]netip.Addr,error){calls++;return nil,errors.New("DoH unavailable")})
	if err==nil{t.Fatal("DNS lookup must fail when DoT and DoH both fail")}
	if calls!=2{t.Fatalf("expected only DoT and DoH, called %d resolver functions",calls)}
	if !strings.Contains(err.Error(),"DoT") || !strings.Contains(err.Error(),"DoH"){t.Fatalf("missing protocol diagnostics: %v",err)}
}

func TestUBlockDNSRejectsEmptyOrInvalidQueryName(t *testing.T) {
	for _,name:=range []string{"","a..b",strings.Repeat("a",64)+".com"} {
		if _,err:=makeDNSQuery(name,1);err==nil{t.Errorf("accepted invalid DNS name %q",name)}
	}
}
