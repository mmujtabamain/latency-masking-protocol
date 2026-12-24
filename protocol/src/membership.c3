module lmp;

import std::collections::list;
import std::collections::map;
import std::core::mem;

// Directional interest index. For every group it keeps dense arrays of publisher and subscriber
// session slots, and for every session the list of its memberships with their positions, so that
// membership checks, swap-delete and disconnect cleanup cost O(1) per membership and nothing ever
// scans all sessions. Direction i -> j is relevant exactly when i != j and P(i) and S(j) share
// a group. Complete membership directories are never sent anywhere.

const char ROLE_PUBLISH = 1;
const char ROLE_SUBSCRIBE = 2;

alias IntList = List{int};

struct GroupSlot
{
	ulong id;
	IntList publishers;
	IntList subscribers;
}

struct Membership
{
	int group;
	char role;
	int position;
	ulong generation;
}

alias MembershipList = List{Membership};
alias GroupSlotList = List{GroupSlot};
alias SessionMemberships = List{MembershipList};
alias GroupMap = HashMap{ulong, int};

struct Index
{
	GroupSlotList groups;
	GroupMap by_id;
	SessionMemberships sessions;
	ulong next_generation;
	bool initialized;
}

fn void Index.init(&self)
{
	if (self.initialized) return;
	self.groups.init(mem);
	self.by_id.init(mem);
	self.sessions.init(mem);
	self.initialized = true;
}

fn void Index.free(&self)
{
	if (!self.initialized) return;
	foreach (&g : self.groups)
	{
		g.publishers.free();
		g.subscribers.free();
	}
	foreach (&s : self.sessions) s.free();
	self.groups.free();
	self.by_id.free();
	self.sessions.free();
	self.initialized = false;
}

fn int Index.group_index(&self, ulong id, bool create)
{
	int? found = self.by_id.get(id);
	if (try found) return found;
	if (!create) return -1;
	GroupSlot slot = { .id = id };
	slot.publishers.init(mem);
	slot.subscribers.init(mem);
	self.groups.push(slot);
	int index = (int)self.groups.len() - 1;
	self.by_id.set(id, index);
	return index;
}

fn MembershipList* Index.of(&self, int session)
{
	while (self.sessions.len() <= (sz)session)
	{
		MembershipList list;
		list.init(mem);
		self.sessions.push(list);
	}
	return self.sessions.get_ref(session);
}

fn int Index.count_role(&self, int session, char role)
{
	if ((sz)session >= self.sessions.len()) return 0;
	int n;
	foreach (m : *self.sessions.get_ref(session)) if (m.role == role) n++;
	return n;
}

// Grants a membership and returns its fresh generation, or 0 when it would exceed the per-session
// bound. Granting an existing membership again issues a new generation.
fn ulong Index.add(&self, int session, ulong group, char role)
{
	MembershipList* mine = self.of(session);
	int g = self.group_index(group, true);
	foreach (&m : *mine)
	{
		if (m.group == g && m.role == role)
		{
			m.generation = ++self.next_generation;
			return m.generation;
		}
	}
	if (self.count_role(session, role) >= MAX_GROUPS_PER_SESSION) return 0;
	GroupSlot* slot = self.groups.get_ref(g);
	IntList* members = role == ROLE_PUBLISH ? &slot.publishers : &slot.subscribers;
	members.push(session);
	Membership m = { .group = g, .role = role, .position = (int)members.len() - 1, .generation = ++self.next_generation };
	mine.push(m);
	return m.generation;
}

fn bool Index.remove(&self, int session, ulong group, char role)
{
	if ((sz)session >= self.sessions.len()) return false;
	int g = self.group_index(group, false);
	if (g < 0) return false;
	MembershipList* mine = self.sessions.get_ref(session);
	for (sz i = 0; i < mine.len(); i++)
	{
		Membership m = mine.get(i);
		if (m.group != g || m.role != role) continue;
		self.detach(session, m);
		mine.remove_unordered_at(i);
		return true;
	}
	return false;
}

// Swap-delete from the group's dense array, fixing the moved member's recorded position.
fn void Index.detach(&self, int session, Membership m)
{
	GroupSlot* slot = self.groups.get_ref(m.group);
	IntList* members = m.role == ROLE_PUBLISH ? &slot.publishers : &slot.subscribers;
	sz last = members.len() - 1;
	if ((sz)m.position != last)
	{
		int moved = members.get(last);
		members.set(m.position, moved);
		foreach (&other : *self.sessions.get_ref(moved))
		{
			if (other.group == m.group && other.role == m.role)
			{
				other.position = m.position;
				break;
			}
		}
	}
	members.remove_last();
}

fn void Index.remove_session(&self, int session)
{
	if ((sz)session >= self.sessions.len()) return;
	MembershipList* mine = self.sessions.get_ref(session);
	foreach (m : *mine) self.detach(session, m);
	mine.clear();
}

fn ulong Index.generation(&self, int session, ulong group, char role)
{
	if ((sz)session >= self.sessions.len()) return 0;
	int g = self.group_index(group, false);
	if (g < 0) return 0;
	foreach (m : *self.sessions.get_ref(session)) if (m.group == g && m.role == role) return m.generation;
	return 0;
}

fn int[] Index.publishers(&self, ulong group)
{
	int g = self.group_index(group, false);
	return g < 0 ? (int[]){} : self.groups.get_ref(g).publishers.array_view();
}

fn int[] Index.subscribers(&self, ulong group)
{
	int g = self.group_index(group, false);
	return g < 0 ? (int[]){} : self.groups.get_ref(g).subscribers.array_view();
}

// The groups a session holds in a role, written to out; returns the count.
fn int Index.groups_of(&self, int session, char role, ulong[] out)
{
	if ((sz)session >= self.sessions.len()) return 0;
	int n;
	foreach (m : *self.sessions.get_ref(session))
	{
		if (m.role != role || n >= out.len) continue;
		out[n++] = self.groups.get_ref(m.group).id;
	}
	return n;
}

// Directional relevance: publisher i reaches subscriber j through at least one shared group.
fn ulong Index.shared_group(&self, int publisher, int subscriber)
{
	if (publisher == subscriber || (sz)publisher >= self.sessions.len() || (sz)subscriber >= self.sessions.len()) return 0;
	foreach (m : *self.sessions.get_ref(publisher))
	{
		if (m.role != ROLE_PUBLISH) continue;
		foreach (n : *self.sessions.get_ref(subscriber))
		{
			if (n.role == ROLE_SUBSCRIBE && n.group == m.group) return self.groups.get_ref(m.group).id;
		}
	}
	return 0;
}
