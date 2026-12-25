module rcsbridge

go 1.26.0

require (
	github.com/google/uuid v1.6.0
	github.com/rs/zerolog v1.35.1
	github.com/skip2/go-qrcode v0.0.0-20200617195104-da1b6568686e
	go.mau.fi/mautrix-gmessages v0.0.0
	go.mau.fi/util v0.12.1-0.20261216160501-f1666fa6a536
)

require (
	github.com/mattn/go-colorable v0.1.14 // indirect
	github.com/mattn/go-isatty v0.0.20 // indirect
	golang.org/x/crypto v0.62.0 // indirect
	golang.org/x/exp v0.0.0-20261214193729-c46b427933ef // indirect
	golang.org/x/net v0.65.0 // indirect
	golang.org/x/sys v0.51.0 // indirect
	golang.org/x/text v0.45.0 // indirect
	google.golang.org/protobuf v1.36.12 // indirect
)

replace (
	go.mau.fi/mautrix-gmessages => ../../gmessages
	go.mau.fi/util => ../../deps/util
	golang.org/x/crypto => ../../deps/crypto
	golang.org/x/exp => ../../deps/exp
	golang.org/x/mod => ../../deps/mod
	golang.org/x/net => ../../deps/net
	golang.org/x/sync => ../../deps/sync
	golang.org/x/sys => ../../deps/sys
	golang.org/x/text => ../../deps/text
	google.golang.org/protobuf => ../../deps/protobuf
)
