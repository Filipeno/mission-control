// Runs on the PC, so it reaches the fixture on loopback.
http.post('http://127.0.0.1:8780/fixture/phone/' + STATE, { body: '{}' })
