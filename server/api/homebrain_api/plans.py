"""Maintenance plan packs: ready-made repeating maintenance tasks added with one tap.

Each item becomes an open "maintenance" entry with a recurrence, so ticking it done rolls the next
one forward from the day it was done (store.mark_done). An entry made from a pack carries the tags
"plan" and "plan:<item key>", which is how the app shows which items are already added."""
import datetime as dt

from . import store

# month, day: when the first one falls due (the next such day from today). None: the 1st of next month.
PACKS = [
    {
        "key": "spring",
        "name": "Spring checklist",
        "about": "Once a year in April, after the snow and before the summer heat.",
        "when": (4, 15),
        "items": [
            ("spring-gutters", "Clean the gutters and downspouts", "Clear leaves and check the downspouts drain away from the house.", None),
            ("spring-roof", "Look over the roof and flashing", "Look for loose or missing shingles and lifted flashing after the winter.", None),
            ("spring-cooling", "Service the AC or heat pump for summer", "Clean or swap the filter, clear the outdoor unit and check it cools.", None),
            ("spring-faucets", "Check outdoor faucets and hoses", "Turn the outdoor water back on and look for leaks or split pipes.", (4, 30)),
            ("spring-sump", "Test the sump pump", "Pour water in the pit and make sure it starts and drains.", None),
            ("spring-foundation", "Check the foundation, siding and decks", "Look for cracks, rot, loose boards and places water collects.", (5, 1)),
            ("spring-screens", "Put the screens back in and check windows", "Repair torn screens and check window seals.", (5, 1)),
        ],
    },
    {
        "key": "fall",
        "name": "Fall checklist",
        "about": "Once a year in October, to get the house ready for winter.",
        "when": (10, 1),
        "items": [
            ("fall-heating", "Service the furnace or boiler", "Have it cleaned and checked before the heating season.", (9, 15)),
            ("fall-faucets", "Shut off and drain outdoor faucets", "Close the inside valves, open the outdoor taps and put the hoses away.", (10, 15)),
            ("fall-gutters", "Clean the gutters after the leaves fall", "Clear them once most of the leaves are down.", (11, 1)),
            ("fall-drafts", "Seal drafts around doors and windows", "Replace worn weatherstripping and caulk gaps.", None),
            ("fall-chimney", "Check the chimney and get it swept", "Look for cracks and have it swept if you burn wood.", None),
            ("fall-outdoor", "Put away outdoor furniture and cover the AC", "Store or cover what the snow would ruin.", (10, 20)),
            ("fall-winter-gear", "Get the snow gear ready", "Check the shovels, ice melt and snow blower before the first storm.", (11, 1)),
        ],
    },
    {
        "key": "year-round",
        "name": "Year-round basics",
        "about": "Small jobs that repeat every few months.",
        "when": None,
        "items": [
            ("yr-hvac-filter", "Change the furnace or HVAC filter", "Every 3 months; more often with pets.", "3 months"),
            ("yr-smoke-co", "Test the smoke and CO alarms", "Press test on each one; change batteries once a year.", "6 months"),
            ("yr-range-hood", "Clean the range hood filter", "Soak it in hot soapy water.", "3 months"),
            ("yr-dryer-vent", "Clean the dryer vent", "Clear lint from the duct and outside flap.", "1 year"),
            ("yr-water-heater", "Flush the water heater", "Drain a few gallons to clear sediment.", "1 year"),
            ("yr-fridge-coils", "Clean the fridge coils", "Vacuum the coils under or behind the fridge.", "1 year"),
            ("yr-gfci", "Test the GFCI outlets", "Press test and reset on each one.", "6 months"),
            ("yr-extinguisher", "Check the fire extinguishers", "Make sure the gauge is in the green and the pin is in.", "1 year"),
        ],
    },
]

LEAD_DAYS = 7


def _next_day(month, day, today):
    d = dt.date(today.year, month, day)
    return d if d >= today else dt.date(today.year + 1, month, day)


def _items(pack, today):
    """A pack's items as dicts, each with its recurrence and first due date."""
    out = []
    for key, title, body, extra in pack["items"]:
        if pack["when"] is None:
            recurrence = extra
            first = (today.replace(day=1) + dt.timedelta(days=32)).replace(day=1)
        else:
            recurrence = "1 year"
            month, day = extra if isinstance(extra, tuple) else pack["when"]
            first = _next_day(month, day, today)
        out.append({"key": key, "title": title, "body": body, "area": "house", "type": "maintenance",
                    "recurrence": recurrence, "first_due": first.isoformat(), "lead_days": LEAD_DAYS})
    return out


def pack(key):
    for p in PACKS:
        if p["key"] == key:
            return p
    raise store.NotFound("no plan pack %s; there are: %s" % (key, ", ".join(p["key"] for p in PACKS)))


def _added(cur):
    """{item key: entry id} for open, undeleted entries made from a pack."""
    cur.execute("""SELECT id, tags FROM entries WHERE deleted_at IS NULL AND status = 'open'
                    AND 'plan' = ANY(tags)""")
    out = {}
    for r in cur.fetchall():
        for t in r["tags"] or []:
            if t.startswith("plan:"):
                out.setdefault(t[5:], str(r["id"]))
    return out


def listing(cur, today):
    added = _added(cur)
    out = []
    for p in PACKS:
        items = _items(p, today)
        for i in items:
            i["added"] = added.get(i["key"])
        out.append({"key": p["key"], "name": p["name"], "about": p["about"], "items": items,
                    "added_count": sum(1 for i in items if i["added"])})
    return {"packs": out}


def add(cur, key, actor, today, item_keys=None, property=None):
    """Adds a pack's items that aren't already there (all, or just [item_keys]). Returns the new
    entries and the keys skipped because they were already added."""
    p = pack(key)
    items = _items(p, today)
    if item_keys:
        wanted = set(item_keys)
        unknown = wanted - {i["key"] for i in items}
        if unknown:
            raise store.Invalid("not in the %s pack: %s" % (key, ", ".join(sorted(unknown))))
        items = [i for i in items if i["key"] in wanted]
    added = _added(cur)
    out = {"added": [], "skipped": []}
    for i in items:
        if i["key"] in added:
            out["skipped"].append(i["key"])
            continue
        data = {"title": i["title"], "body": i["body"], "type": "maintenance", "area": i["area"],
                "recurrence": i["recurrence"], "next_due": i["first_due"], "lead_days": i["lead_days"],
                "tags": ["plan", "plan:" + i["key"]], "source": "app" if actor == "chris" else "chat",
                "review_status": "reviewed"}
        if property:
            data["property"] = property
        out["added"].append(store.create(cur, "entries", data, actor))
    return out
