// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//
// Stands in for kdeconnectd in carriers.sh: listens where the laptop's carrier connects, and does what
// the phone's test asks for on the link. Usage: node carriers.mjs <socket>
import {createHash, randomBytes} from 'node:crypto';
import net from 'node:net';
import readline from 'node:readline';

let control = null;
let next = 1;
const waiting = new Map();
const order = o => control.write(`${JSON.stringify(o)}\n`);
const sha = data => createHash('sha256').update(data).digest('hex');

function offer(link, size) {
    const data = randomBytes(size);
    const server = net.createServer(socket => socket.end(data)).listen(0, '127.0.0.1', () => {
        const {port} = server.address();
        order({do: 'announce', port, kind: 'bulk', seconds: 30});
        // The announcement travels on another connection than the answer
        setTimeout(() => link.write(`offer ${port} ${sha(data)}\n`), 100);
    });
}

function fetchFrom(link, port) {
    const id = next++;
    waiting.set(id, local => {
        const hash = createHash('sha256');
        const done = () => link.write(`fetched ${hash.digest('hex')}\n`);
        const socket = net.connect(local, '127.0.0.1').on('data', d => hash.update(d));
        socket.on('error', () => {}).on('close', done);
    });
    order({do: 'connect', id, port, kind: 'bulk'});
}

net.createServer(socket => {
    socket.on('error', () => {});
    const lines = readline.createInterface({input: socket});
    lines.on('error', () => {});
    let role = null;
    lines.on('line', line => {
        if (!role) {
            ({role} = JSON.parse(line));
            if (role === 'control')
                control = socket;
            return;
        }
        if (role === 'control') {
            const said = JSON.parse(line);
            if (said.ev === 'port')
                waiting.get(said.id)?.(said.local);
            return;
        }
        const [word, value] = line.split(' ');
        if (word === 'hello')
            socket.write('hello back\n');
        else if (word === 'offer')
            offer(socket, Number(value));
        else if (word === 'fetch')
            fetchFrom(socket, Number(value));
        else if (word === 'bye')
            order({do: 'bye', why: 'sleep'});
    });
}).listen(process.argv[2], () => console.log('ready'));
