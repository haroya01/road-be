from collections import namedtuple

Call = namedtuple("Call", "station arrive depart head", defaults=("",))
Run = namedtuple("Run", "id service head calls")
