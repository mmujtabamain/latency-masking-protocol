module shared;

import std::core::mem;

// Leave room for the sum of sending and processing delays inside the player timeout.
const int MAX_DELAY_MS = 2000;

struct DelayField
{
	char[16] draft;
	int length;
	bool invalid;
}

fn void DelayField.edit(DelayField* self, String value)
{
	self.length = 0;
	if (value.len > self.draft.len) return;
	self.length = (int)value.len;
	if (self.length > 0) mem::copy(&self.draft, value.ptr, self.length);
}

fn String DelayField.value(DelayField* self)
{
	return (String)self.draft[:self.length];
}

fn int DelayField.milliseconds(DelayField* self)
{
	String value = self.value().trim();
	for (sz i = 0; i < value.len; i++)
	{
		if (value[i] < '0' || value[i] > '9') return -1;
	}
	int delay = value.to_int() ?? -1;
	return delay <= MAX_DELAY_MS ? delay : -1;
}
