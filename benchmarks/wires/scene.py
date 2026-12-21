# SPDX-License-Identifier: EPL-2.0
"""Generate a separate Kura XML snapshot from the sandbox's post-login seed."""
import argparse
import json
from xml.etree import ElementTree as ET

args = argparse.ArgumentParser()
args.add_argument("template")
args.add_argument("output")
args.add_argument("drivers", type=int)
args.add_argument("assets_per_driver", type=int)
args.add_argument("channels", type=int)
args.add_argument("--large-first", type=int)
args.add_argument("--graph-drivers", type=int)
args.add_argument("--extra-drivers", type=int, choices=(0,1,2), default=0)
opt = args.parse_args()
ns = "http://eurotech.com/esf/2.0"
ET.register_namespace("esf", ns)
prefix = "{" + ns + "}"
root = ET.parse(opt.template).getroot()
assert not any(c.get("pid").startswith(("PLC-", "Asset-")) for c in root)
graph_pid = "org.eclipse.kura.wire.graph.WireGraphService"
for c in list(root):
    if c.get("pid") == graph_pid:
        root.remove(c)

def component(pid, factory, values):
    node = ET.SubElement(root, prefix+"configuration", pid=pid)
    props = ET.SubElement(node, prefix+"properties")
    values["kura.service.pid"] = pid
    if factory:
        values["kura.service.name"] = pid
        values["service.factoryPid"] = factory
    else:
        values["service.pid"] = pid
    for key, value in values.items():
        kind = {bool:"Boolean", int:"Integer", str:"String"}[type(value)]
        prop = ET.SubElement(props, prefix+"property", array="false", encrypted="false", name=key, type=kind)
        ET.SubElement(prop, prefix+"value").text = str(value).lower() if kind=="Boolean" else str(value)

components = []
wires = []
total = 0
for d in range(opt.drivers + opt.extra_drivers):
    component(f"PLC-{d+1:03}", "bench.Sim", {"station": d+1, "location": f"Line {d//10+1}"})
for d in range(opt.drivers):
    driver = f"PLC-{d+1:03}"
    for a in range(opt.assets_per_driver):
        asset = f"Asset-{d+1:03}-{a+1:02}"
        props = {"asset.desc": f"Station {d+1} rack {a+1}", "driver.pid":driver, "request.timeout":10,
                 "emit.all.channels":False, "timestamp.mode":"NO_TIMESTAMPS", "emit.errors":False,
                 "emit.connection.errors":False}
        count = opt.large_first if not (d or a) and opt.large_first else opt.channels
        for i in range(count):
            total += 1
            name = f"Point{i+1:04}"
            for key, value in {"+type":"READ", "+value.type":"INTEGER", "+enabled":True,
                               "register":i+1, "+unit":"rpm"}.items():
                props[name+"#"+key] = value
        component(asset, "org.eclipse.kura.wire.WireAsset", props)
        if opt.graph_drivers is not None and d >= opt.graph_drivers:
            continue
        if a:
            wires.append(dict(emitter=components[-1]["pid"], receiver=asset, emitterPort=0, receiverPort=0))
        col = (d%4)*opt.assets_per_driver+a
        components.append(dict(pid=asset, inputPortCount=1, outputPortCount=1,
                               renderingProperties=dict(position=dict(x=40+col*195,y=50+(d//4)*112),
                                                        inputPortNames={},outputPortNames={})))
component(graph_pid, None, {"WireGraph":json.dumps(dict(components=components, wires=wires),separators=(',',':'))})
with open(opt.output, 'xb') as out:
    ET.ElementTree(root).write(out, encoding="UTF-8", xml_declaration=True)
print(json.dumps(dict(drivers=opt.drivers + opt.extra_drivers, assets=opt.drivers*opt.assets_per_driver, nodes=len(components), channels=total, wires=len(wires))))
