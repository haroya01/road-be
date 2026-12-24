from collections import namedtuple

Call = namedtuple("Call", "station arrive depart head board", defaults=("", True))
Run = namedtuple("Run", "id service head calls kind", defaults=("",))
